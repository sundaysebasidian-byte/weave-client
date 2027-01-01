using System.Collections.ObjectModel;
using Weave.Windows.Core;

namespace Weave.Windows;

internal sealed partial class WeaveAppModel : IAsyncDisposable
{
    // Reuse the shipping updater's enrolled PUBLIC resource for the optional
    // network check only. No access to signing material or update installation.
    private static readonly Lazy<byte[]?> HealthProbeKey = new(() =>
    {
        try
        {
            using var source = typeof(WeaveAppModel).Assembly.GetManifestResourceStream("Weave.Windows.UpdateKey");
            if (source is null || source.Length is < 1 or > 2048) return null;
            var key = new byte[(int)source.Length];
            source.ReadExactly(key);
            return key;
        }
        catch (Exception error) when (error is IOException or NotSupportedException) { return null; }
    });
    private readonly string _dataDirectory = AppPaths.DataRoot;
    private volatile bool _previewConnected;
    private readonly SubscriptionVault _vault;
    private readonly AppRouteStore _routeStore;
    private readonly NamedExitGroupStore _namedGroupStore;
    private ServiceRouteStore ServiceStore => new(Path.Combine(_dataDirectory, "service-routes.bin"));
    private readonly SubscriptionImporter _importer;
    private readonly MihomoConfigBuilder _configBuilder = new();
    private readonly WindowsSystemProxy _systemProxy;
    internal ConnectionAttemptJournal ConnectionAttempts { get; }
    private MihomoProcess? _process;
    private BrokerClient? _broker;
    private RuntimeSession? _runtimeSession;
    private volatile bool _runtimeCleanupPending;
    private readonly NodeProbeSession _nodeProbeSession = new();
    private readonly SessionDashboardExit _dashboardExit = new();
    private volatile ConnectionEndpoint? _activeConnection;
    public ConnectionEndpoint? ActiveConnection { get => _activeConnection; private set => _activeConnection = value; }
    private volatile ConnectionHealthState _health;
    public ConnectionHealthState Health { get => _health; private set => _health = value; }
    private readonly SemaphoreSlim _connectionGate = new(1, 1);
    private readonly CoreExitRecoveryOwner _coreExitRecovery = new();
    private readonly DurableRouteEdits _routeEdits;
    private readonly InitialConfigRead _initialConfig = new();
    // Serializes recheck publication with observed network/core invalidation.
    // The connection gate already serializes actual connect/disconnect with a recheck.
    private readonly object _networkEvidenceGate = new();
    private long _networkRevision;
    public long NetworkRevision => Interlocked.Read(ref _networkRevision);
    /// <summary>May be raised on a worker thread; subscribers must marshal to the UI thread.</summary>
    public event EventHandler? StatusChanged;
    /// <summary>The core stopped although nobody asked for it. Raised on a worker.</summary>
    internal event EventHandler? CoreLost;
    public WindowsNetworkOptions NetworkOptions { get; set; } = new();

    public WeaveAppModel()
    {
        _importer = new SubscriptionImporter(resolveHost: (host, token) =>
        {
            var broker = _broker;
            if (broker is not null) return broker.ResolveHostAsync(host, token);
            var process = _process;
            return process is not null
                ? process.ResolveHostAsync(host, token)
                : System.Net.Dns.GetHostAddressesAsync(host, token);
        });
        _systemProxy = new WindowsSystemProxy(_dataDirectory);
        ConnectionAttempts = new(Path.Combine(_dataDirectory, "last-connection-attempt.json"));
        _vault = new SubscriptionVault(
            Path.Combine(_dataDirectory, "subscriptions.bin"),
            new WindowsDpapiProtector());
        _routeStore = new AppRouteStore(
            Path.Combine(_dataDirectory, "app-routes.bin"),
            new WindowsDpapiProtector());
        _namedGroupStore = new NamedExitGroupStore(Path.Combine(_dataDirectory,"named-exit-groups.bin"),new WindowsDpapiProtector());
        _routeEdits = new DurableRouteEdits(AppRoutes, async snapshot =>
        {
            try { await Task.Run(() => _routeStore.Save(snapshot)); }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                throw new IOException(L.T("分流规则未保存，原有规则未变。请关闭占用规则文件的程序或检查可用空间，然后重试。"), ex);
            }
        }, RequireLibraryReady);
    }

    public ObservableCollection<SubscriptionRecord> Subscriptions { get; } = new();

    public ObservableCollection<WindowsAppRoute> AppRoutes { get; } = new();

    /// <summary>Replaced as a whole after it was saved.</summary>
    internal IReadOnlyList<ServiceRoute> Services { get; private set; } = [];

    /// <summary>Everything that names a subscription or node besides the default exit.</summary>
    internal WindowsAppRoute[] RoutesInUse => [.. AppRoutes, .. Services.Select(route => route.AsAppRoute())];

    internal async Task SaveServiceAsync(ServiceRoute route)
    {
        RequireLibraryReady();
        if (route.Target.Kind is RouteKind.Automatic or RouteKind.FixedNode or RouteKind.NamedGroup)
            _ = ProcessRuleCompiler.CompileTarget(route.Target, Subscriptions.ToDictionary(record => record.Id, StringComparer.Ordinal), route.DisplayName, ResolveNamedTarget(route.Target));
        await SaveServicesAsync(Services.Any(item => item.Id == route.Id)
            ? Services.Select(item => item.Id == route.Id ? route : item).ToArray() : [.. Services, route]);
    }

    internal Task<(string Address, RuleList List)> DownloadListAsync(string source, CancellationToken token) => _importer.DownloadListAsync(source, token);

    internal Task RemoveServiceAsync(string id) => SaveServicesAsync(Services.Where(route => route.Id != id).ToArray());

    private async Task SaveServicesAsync(ServiceRoute[] next)
    {
        RequireLibraryReady();
        try { await Task.Run(() => ServiceStore.Save(next)); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        { throw new IOException(L.T("分流规则未保存，原有规则未变。请关闭占用规则文件的程序或检查可用空间，然后重试。"), error); }
        Services = next;
    }

    public bool IsConnected => _previewConnected || _broker?.IsReady == true || _process?.IsReady == true;

    /// <summary>Preview only (WEAVE_PREVIEW_STATE=connected): shows the connected UI without a core. Cleared by disconnecting.</summary>
    public bool IsPreviewSession => _previewConnected;

    internal void EnterPreviewConnected(DashboardExitSelection? selection = null)
    {
        // This is the existing explicitly synthetic preview, not a controller or runtime.
        var counts = new Dictionary<string, int>();
        if (selection?.Profile is { } profile) counts["provider-" + profile.Id] = selection.NodeCount;
        PublishActiveConnection(new(0, false, counts), selection ?? DashboardExitSelection.Unknown(false));
        _previewConnected = true;
        Health = ConnectionHealthState.Reachable;
        Status = "已连接 · 系统代理";
    }

    private void PublishActiveConnection(ConnectionEndpoint endpoint, DashboardExitSelection selection)
    {
        // Publish the display binding before the endpoint becomes visible.
        // Readers of an older endpoint cannot inherit this new snapshot.
        _dashboardExit.Publish(endpoint, selection);
        ActiveConnection = endpoint;
    }

    internal DashboardExitView? ResolveDashboardExit(bool connected, ConnectionEndpoint? endpoint,
        bool connecting, DashboardExitSelection? pending) => _dashboardExit.Resolve(connected, endpoint, connecting, pending);

    /// <summary>Preview only: adds synthetic subscriptions to the in-memory list. Never touches the vault.</summary>
    internal void AddPreviewSubscriptions(IEnumerable<SubscriptionRecord> records)
    {
        foreach (var record in records) Subscriptions.Add(record);
        Status = "未连接";
    }

    public SessionEventJournal SessionEvents { get; } = new();
    private volatile string _status = "未连接";
    public string Status { get => L.T(_status) + (IsConnected && ActiveConnection is { RequiresTun: true } connection
        ? TunReadiness.StatusSuffix(connection.TunIpv6) : "") + (_runtimeCleanupPending ? " · " + L.T("会话配置尚未清理") : ""); private set { _status = value; if (!_previewConnected) SessionEvents.Record(value); } }

    /// <summary>Registry recovery, DPAPI and vault reads run on a worker; only the collections are filled on the caller's (UI) thread.</summary>
    internal Preferences? InitialPreferences { get; private set; }
    private Preferences? ReadPreferences()
    {
        byte[] encrypted;
        try { encrypted = File.ReadAllBytes(Path.Combine(_dataDirectory, "preferences.bin")); }
        catch (FileNotFoundException) { return null; }
        catch (DirectoryNotFoundException) { return null; }
        var plain = new WindowsDpapiProtector().Unprotect(encrypted);
        try { return System.Text.Json.JsonSerializer.Deserialize<Preferences>(plain)
                ?? throw new System.Text.Json.JsonException("The saved preferences are null."); }
        finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(plain); }
    }

    public Task LoadAsync(CancellationToken token = default) => _initialConfig.EnsureLoadedAsync(() => LoadOnceAsync(token), token);

    private async Task LoadOnceAsync(CancellationToken token)
    {
        var loaded = await Task.Run(() =>
        {
            _systemProxy.Recover();
            var retained = RuntimeSession.Recover(Path.Combine(_dataDirectory, "runtime-sessions")).Retained > 0;
            return (Retained: retained, Subscriptions: _vault.List(), Routes: _routeStore.Load(), Services: ServiceStore.Load(), Preferences: ReadPreferences(), NamedGroups: ReadNamedGroupsOrHold());
        }, token);
        token.ThrowIfCancellationRequested();
        InitialPreferences = loaded.Preferences;
        Services = loaded.Services;
        NamedGroups = loaded.NamedGroups;
        _runtimeCleanupPending = loaded.Retained;
        Subscriptions.Clear();
        AppRoutes.Clear();
        try { UsageStore.Restore(loaded.Subscriptions); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception or
            System.Security.Cryptography.CryptographicException or System.Text.Json.JsonException) { }
        foreach (var subscription in loaded.Subscriptions)
        {
            Subscriptions.Add(subscription);
        }

        foreach (var route in loaded.Routes)
        {
            AppRoutes.Add(route);
        }

        Status = Subscriptions.Count == 0 ? "请先导入订阅" : "未连接";
    }

    public async Task<SubscriptionRecord> ImportTextAsync(string name, string source, string payload, CancellationToken cancellationToken = default)
    {
        var receipt = await ImportTextWithReceiptAsync(name, source, payload, cancellationToken);
        if (receipt.Presentation != ArchivePresentation.Published)
            throw new InvalidOperationException(L.T(ArchiveLibraryPublication.ReopenMessage));
        return receipt.Record;
    }

    internal async Task<ProfileImportReceipt> ImportTextWithReceiptAsync(
        string name, string source, string payload, CancellationToken token,
        Func<SubscriptionRecord, SubscriptionRecord, Task<bool>>? confirm = null)
    {
        RequireLibraryReady();
        var record = await _importer.ImportTextAsync(name, source, payload, token);
        if (!AnonymousClipboardImport.IsIndependent(name, source))
            return await StoreImportedAsync(record, name, token, confirm);
        return await StoreAnonymousClipboardAsync(record, token);
    }

    internal async Task<ProfileImportReceipt> ImportManualProxyWithReceiptAsync(ManualProxyMaterial material, CancellationToken token)
    {
        RequireLibraryReady();
        token.ThrowIfCancellationRequested();
        // The structured name is the display name only. The exact existing
        // anonymous local add path owns identity and duplicate detection.
        var record = await _importer.ImportTextAsync(material.Name, AnonymousClipboardImport.ManualSource, material.ProviderYaml, token);
        return await StoreAnonymousClipboardAsync(record, token);
    }

    private async Task<ProfileImportReceipt> StoreAnonymousClipboardAsync(SubscriptionRecord record, CancellationToken token)
    {
        RequireLibraryReady();
        token.ThrowIfCancellationRequested();
        ClipboardAddCommit? committed = null;
        SubscriptionRecord? presented = null;
        var publication = await _libraryPublication.CommitAndPublishAsync<SubscriptionRecord>(async () =>
        {
            var acknowledged = await Task.Run(() => _vault.AddAnonymousClipboard(record, token), token);
            committed = acknowledged;
            return new[] { acknowledged.Record };
        }, durable =>
        {
            // The gate also covers verifying an existing durable duplicate
            // against the exact UI record; an inconsistent view must reopen.
            if (committed!.Value.Added)
            {
                if (Subscriptions.Any(item => item.Id == durable.Id || item.Source == durable.Source))
                    throw new InvalidOperationException(L.T(ArchiveLibraryPublication.ReopenMessage));
                Subscriptions.Add(durable);
                presented = durable;
            }
            else
            {
                var matches = Subscriptions.Where(item => item.Id == durable.Id).Take(2).ToArray();
                if (matches.Length != 1 || !SubscriptionVault.SameProfile(matches[0], durable))
                    throw new InvalidOperationException(L.T(ArchiveLibraryPublication.ReopenMessage));
                presented = matches[0]; // same reference, history, route identity; no publication
            }
        });
        var result = committed!.Value;
        return new(presented ?? result.Record, result.Added ? ProfileImportDisposition.Added : ProfileImportDisposition.Unchanged, publication.Presentation);
    }

    public async Task<SubscriptionRecord> ImportUrlAsync(string name, string source, CancellationToken cancellationToken)
    {
        var receipt = await ImportUrlWithReceiptAsync(name, source, cancellationToken);
        if (receipt.Presentation != ArchivePresentation.Published)
            throw new InvalidOperationException(L.T(ArchiveLibraryPublication.ReopenMessage));
        return receipt.Record;
    }

    internal async Task<ProfileImportReceipt> ImportUrlWithReceiptAsync(string name, string source, CancellationToken token,
        Func<SubscriptionRecord, SubscriptionRecord, Task<bool>>? confirm = null)
    {
        RequireLibraryReady();
        source = SubscriptionLink.Upgraded(source);
        var existing = Subscriptions.FirstOrDefault(item => item.Source == (SubscriptionLink.Read(source)?.Address ?? source.Trim()));
        var record = await _importer.ImportUrlAsync(name, source, token, existing?.Options, allowMissing: existing is null);
        return await StoreImportedAsync(record, name, token, confirm);
    }

    public async Task<SubscriptionRecord> ImportFileAsync(string name, string path, CancellationToken cancellationToken = default)
    {
        var receipt = await ImportFileWithReceiptAsync(name, path, cancellationToken);
        if (receipt.Presentation != ArchivePresentation.Published)
            throw new InvalidOperationException(L.T(ArchiveLibraryPublication.ReopenMessage));
        return receipt.Record;
    }

    internal async Task<ProfileImportReceipt> ImportFileWithReceiptAsync(string name, string path, CancellationToken token,
        Func<SubscriptionRecord, SubscriptionRecord, Task<bool>>? confirm = null)
    {
        RequireLibraryReady();
        var record = await _importer.ImportFileAsync(name, path, token);
        return await StoreImportedAsync(record, name, token, confirm);
    }


    internal async Task<(int Total, IReadOnlyList<ArchivedProvider> Adds)> PreviewArchiveAsync(string path, CancellationToken token)
    {
        RequireLibraryReady();
        return await Task.Run(() =>
        {
            var entries = PortableSubscriptionArchive.Read(path, _importer, token);
            return (entries.Count, _vault.SelectArchiveAdds(entries, false, token));
        }, token);
    }

    private readonly ArchiveLibraryPublication _libraryPublication = new();
    internal bool LibraryViewUsable => _libraryPublication.IsUsable;
    internal bool LibraryRequiresReopen => _libraryPublication.RequiresReopen;

    private void RequireLibraryReady()
    {
        _initialConfig.RequireReady();
        _libraryPublication.RequireUsable();
    }

    internal BackupContent ReadBackup(IReadOnlyDictionary<string, string> entries, BackupContent current, CancellationToken token) =>
        BackupDocument.ReadAdditions(entries, current, _importer, token);

    /// <summary>Subscriptions first: the exits name them.</summary>
    internal async Task AddFromBackupAsync(BackupContent added, CancellationToken token, IReadOnlyList<NamedExitGroup>? reviewedGroups = null)
    {
        RequireLibraryReady();
        if (NamedGroups is null || reviewedGroups is not null && !ReferenceEquals(reviewedGroups,NamedGroups.Groups))
            throw new InvalidDataException(L.T("策略组已变化，请重新打开后再保存。"));
        var groupSnapshot=NamedGroups ?? throw new InvalidDataException(L.T("策略组存储无法验证，未覆盖原数据。"));
        if (added.Subscriptions.Count > 0)
        {
            var outcome = await _libraryPublication.CommitAndPublishAsync<SubscriptionRecord>(async () =>
            {
                await Task.Run(() => _vault.Merge(added.Subscriptions, token), token);
                return added.Subscriptions;
            }, ReplaceInCollection);
            if (outcome.Presentation == ArchivePresentation.LibraryReopenRequired) RequireLibraryReady();
        }
        // Publish groups only after their restored providers are durable.
        // A failed group CAS stops before publishing any dependent app/domain routes.
        if(added.Groups.Count>0)
        {
            NamedExitGroup[] importedGroups=[..groupSnapshot.Groups,..added.Groups];
            await SaveNamedGroupsAsync(groupSnapshot,importedGroups,null);
        }
        foreach(var service in added.Services) _=ResolveNamedTarget(service.Target);
        if (added.Services.Count > 0) await SaveServicesAsync([.. Services, .. added.Services]);
        foreach (var route in added.Apps) await AddOrReplaceRouteAsync(route);
    }

    internal Task<ArchiveImportOutcome> ImportArchiveAddsAsync(IReadOnlyList<ArchivedProvider> approved, CancellationToken token)
    {
        RequireLibraryReady();
        return _libraryPublication.CommitAndPublishAsync(
            () => Task.Run(() => _vault.SelectArchiveAdds(approved, true, token), token),
            item => ReplaceInCollection(item.Parsed));
    }

    // Runs on the UI thread (callers await without ConfigureAwait(false)): identity lookup and the collection are UI-owned.
    // Cancellation is honoured up to the vault write; once the write starts it is allowed to finish.
    private async Task<ProfileImportReceipt> StoreImportedAsync(SubscriptionRecord imported, string requestedName,
        CancellationToken token, Func<SubscriptionRecord, SubscriptionRecord, Task<bool>>? confirm)
    {
        token.ThrowIfCancellationRequested();
        RequireLibraryReady();
        var library = Subscriptions.ToArray();
        var existing = DirectProfileImport.Existing(library, imported);
        if (existing is not null)
        {
            RequireCurrentProfileReference(existing);
            // An omitted import name is not consent to remove a custom name.
            if (string.IsNullOrWhiteSpace(requestedName)) imported.Name = existing.Name;
            var receipt = await ReviewAndReplaceAsync(existing, imported, token,
                confirm ?? ((_, _) => throw new InvalidOperationException(L.T(DirectProfileImport.ReviewRequiredMessage))),
                requireCurrentReference: true, directImport: true);
            return new(receipt.Subject, receipt.Outcome switch
            {
                ProfileRefreshResult.Updated => ProfileImportDisposition.Updated,
                ProfileRefreshResult.Unchanged => ProfileImportDisposition.Unchanged,
                ProfileRefreshResult.Declined => ProfileImportDisposition.Declined,
                _ => throw new InvalidOperationException(L.T(DirectProfileImport.ConflictMessage)),
            }, receipt.Presentation);
        }

        var record = DirectProfileImport.IndependentIdentity(imported, library);
        var publication = await ProfileEditPhases.RunAsync(ProfileEditPhase.Persistence,
            () => _libraryPublication.CommitAndPublishAsync<SubscriptionRecord>(async () =>
            {
                await Task.Run(() => _vault.AddDirectImport(record, token), token);
                return new[] { record };
            }, committed =>
            {
                if (DirectProfileImport.Existing(Subscriptions.ToArray(), committed) is not null ||
                    Subscriptions.Any(row => row.Id == committed.Id))
                    throw new InvalidOperationException(L.T(ArchiveLibraryPublication.ReopenMessage));
                Subscriptions.Add(committed);
            }), token);
        SaveProviderUsage();
        return new(record, ProfileImportDisposition.Added, publication.Presentation);
    }

    private ProviderUsageStore UsageStore => new(Path.Combine(_dataDirectory, "subscription-usage.bin"), new WindowsDpapiProtector());

    // Only a convenience: a refresh reports the quota again.
    private void SaveProviderUsage()
    {
        try { UsageStore.Save(Subscriptions); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception) { }
    }

    internal async Task<ArchiveImportOutcome> ImportTransferAsync(IReadOnlyList<TransferSubscription> items, CancellationToken cancellationToken = default)
    {
        RequireLibraryReady();
        // Parse every selected subscription before the single atomic vault write.
        var parsed = new List<SubscriptionRecord>(items.Count);
        foreach (var item in items)
            parsed.Add(await _importer.ImportTextAsync(item.Name, item.Source, item.Payload, cancellationToken));
        var merged = parsed.Select(PreserveIdentity).ToArray();
        if (merged.Select(item => item.Id).Distinct().Count() != merged.Length)
            throw new InvalidDataException(L.T("传输包包含重复订阅，请在发送端分别选择"));
        cancellationToken.ThrowIfCancellationRequested();
        RequireLibraryReady();
        return await _libraryPublication.CommitAndPublishAsync<SubscriptionRecord>(async () =>
        {
            await Task.Run(() => _vault.Merge(merged, cancellationToken), cancellationToken);
            return merged; // the write was acknowledged; cancellation now cannot undo it
        }, ReplaceInCollection);
    }

    public bool Remove(string id)
    {
        EnsureSubscriptionCanBeRemoved(id);
        var removed = _vault.Remove(id);
        if (removed) RemoveFromCollection(id);
        return removed;
    }

    // Call on the UI thread and retain its context for the collection update.
    public async Task<bool> RemoveAsync(string id, CancellationToken cancellationToken = default)
    {
        EnsureSubscriptionCanBeRemoved(id);
        var removed = await _vault.RemoveAsync(id, cancellationToken);
        if (removed) RemoveFromCollection(id);
        return removed;
    }

    // The user confirmed these actual UI records, not arbitrary newer records
    // that happen to have the same IDs. Check the whole batch before any write.
    internal Task<ArchiveImportOutcome> RemoveReviewedBatchAsync(
        IReadOnlyList<SubscriptionRecord> approved, CancellationToken token)
    {
        RequireLibraryReady();
        var subjects = approved.ToArray();
        var ids = new HashSet<string>(StringComparer.Ordinal);
        if (subjects.Length == 0) throw new InvalidOperationException(L.T("请先选择要删除的订阅"));
        foreach (var subject in subjects)
        {
            token.ThrowIfCancellationRequested();
            if (subject is null || !ids.Add(subject.Id))
                throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
            RequireCurrentProfileReference(subject);
        }
        foreach(var id in ids) EnsureNoNamedGroupReference(id);
        if (RoutesInUse.Any(route => route.Target.SubscriptionId is { } id && ids.Contains(id)))
            throw new InvalidOperationException(L.T("请先删除或改选引用此订阅的分流规则，避免意外改走其他出口。"));
        return _libraryPublication.CommitAndPublishAsync<SubscriptionRecord>(
            () => _vault.RemoveReviewedBatchAsync(subjects, token), subject =>
            {
                // A durable acknowledgement belongs to this reviewed record.
                // Never remove a different in-memory replacement by ID.
                RequireCurrentProfileReference(subject);
                SubscriptionReplacing?.Invoke();
                try
                {
                    if (!Subscriptions.Remove(subject))
                        throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
                }
                finally { SubscriptionReplaced?.Invoke(); }
            });
    }

    private void EnsureSubscriptionCanBeRemoved(string id)
    {
        RequireLibraryReady();
        EnsureNoNamedGroupReference(id);
        if (RoutesInUse.Any(route => route.Target.SubscriptionId == id))
            throw new InvalidOperationException(L.T("请先删除或改选引用此订阅的分流规则，避免意外改走其他出口。"));
    }

    private void EnsureNoNamedGroupReference(string id)
    {
        if(NamedGroups is null) throw new InvalidOperationException(L.T("策略组存储无法验证，未覆盖原数据。"));
        if(NamedGroupProfileImpact.Nodes(NamedGroups.Groups,id).Count>0)
            throw new InvalidOperationException(L.T("此订阅仍被策略组引用，请先移除相应组成员。"));
    }

    private void RemoveFromCollection(string id)
    {
        var item = Subscriptions.FirstOrDefault(subscription => subscription.Id == id);
        if (item is not null) Subscriptions.Remove(item);
    }

    internal bool IsCurrentProfileReference(SubscriptionRecord expected) =>
        Subscriptions.Count(record => string.Equals(record.Id, expected.Id, StringComparison.Ordinal)) == 1 &&
        Subscriptions.Any(record => ReferenceEquals(record, expected));

    private void RequireCurrentProfileReference(SubscriptionRecord expected)
    {
        if (!IsCurrentProfileReference(expected))
            throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
    }

    // Explicit failed-only retry preflight. Never reread/activate the library
    // or invoke system recovery. The UI rechecks exact current ownership after
    // this worker read, before granting an actual request.
    internal async Task<bool> VerifyRetryProfileAsync(SubscriptionRecord expected, CancellationToken token)
    {
        RequireLibraryReady();
        if (!IsCurrentProfileReference(expected) || !ProfileRefresh.CanRefresh(expected)) return false;
        bool matches;
        try { matches = await Task.Run(() => _vault.MatchesCurrent(expected, token), token); }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { throw; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.Text.Json.JsonException
            or System.Security.Cryptography.CryptographicException or System.ComponentModel.Win32Exception or OperationCanceledException)
        {
            throw new ProfileRetrySourceUnverified();
        }
        token.ThrowIfCancellationRequested();
        RequireLibraryReady();
        if (!IsCurrentProfileReference(expected) || !ProfileRefresh.CanRefresh(expected)) return false;
        if (!matches) throw new ProfileRetrySourceUnverified();
        return true;
    }

    // The ordinary refresh action now classifies exceptions only inside the
    // actual remote fetch/parse call. Review, persistence and publication never
    // run inside the old generic batch's remote-error catch.
    // Scheduled check is a read-only remote fetch. No quota retirement,
    // durable write, undo mutation, publication, reconnect, or review dialog.
    internal async Task<(ScheduledCheckOutcome Outcome, SubscriptionRecord? Candidate)> CheckScheduledProfileAsync(
        ScheduleSubject subject, CancellationToken token)
    {
        var record = subject.Record;
        if (!LibraryViewUsable || !subject.Matches(record) || !IsCurrentProfileReference(record) ||
            !await VerifyRetryProfileAsync(record, token)) return (ScheduledCheckOutcome.Stale, null);
        token.ThrowIfCancellationRequested();
        if (!LibraryViewUsable || !subject.Matches(record) || !IsCurrentProfileReference(record))
            return (ScheduledCheckOutcome.Stale, null);
        var fetched = await RemoteProfileFetch.FetchAsync(_importer, record, token);
        token.ThrowIfCancellationRequested();
        if (!LibraryViewUsable || !subject.Matches(record) || !IsCurrentProfileReference(record))
            return (ScheduledCheckOutcome.Stale, null);
        if (fetched.Candidate is not { } parsed) return (ScheduledCheckOutcome.Failed, null);
        // Use the immutable captured input on the worker, not a live UI-owned record/list.
        var captured = new SubscriptionRecord { Id = subject.Id, Name = subject.Name, Source = subject.Source,
            Payload = subject.Payload, ProviderYaml = subject.ProviderYaml, Nodes = subject.Nodes.ToList(), Options = subject.Options };
        var unchanged = await Task.Run(() => ProfileRefresh.SameContents(captured,
            SubscriptionReconciliation.PreserveNodeIds(captured, parsed)), token);
        token.ThrowIfCancellationRequested();
        if (!LibraryViewUsable || !subject.Matches(record) || !IsCurrentProfileReference(record))
            return (ScheduledCheckOutcome.Stale, null);
        return unchanged
            ? (ScheduledCheckOutcome.Unchanged, null)
            : (ScheduledCheckOutcome.ReviewReady, parsed);
    }

    // An explicit user action reviews the exact fetched response, using the
    // existing replacement transaction. No second GET and no automatic commit.
    internal async Task<ProfileRefreshReceipt> ReviewScheduledProfileAsync(PreparedSubscriptionReview prepared,
        Func<bool> owns, CancellationToken token, Func<SubscriptionRecord, SubscriptionRecord, Task<bool>> confirm)
    {
        var before = prepared.Ticket.Subject;
        var record = before.Record;
        bool Current() => owns() && LibraryViewUsable && IsCurrentProfileReference(record) &&
            before.Matches(record) && prepared.Candidate.Matches(prepared.Candidate.Record);
        if (!Current() || !await VerifyRetryProfileAsync(record, token))
            throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
        token.ThrowIfCancellationRequested();
        if (!Current()) throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
        async Task<bool> ConfirmCurrent(SubscriptionRecord old, SubscriptionRecord next)
        {
            if (!Current()) return false;
            var approved = await confirm(old, next);
            token.ThrowIfCancellationRequested();
            if (approved && !Current()) throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
            return approved;
        }
        return await ReviewAndReplaceAsync(record, prepared.Candidate.Record, token, ConfirmCurrent, requireCurrentReference: true);
    }

    internal async Task<ProfileRefreshReceipt> RefreshWithReportAsync(
        SubscriptionRecord existing, CancellationToken token, Func<SubscriptionRecord, SubscriptionRecord, Task<bool>> confirm)
    {
        RequireLibraryReady();
        RequireCurrentProfileReference(existing);
        token.ThrowIfCancellationRequested();
        var fetched = await RemoteProfileFetch.FetchAsync(_importer, existing, token);
        token.ThrowIfCancellationRequested();
        RequireLibraryReady();
        RequireCurrentProfileReference(existing);
        if (fetched.OutcomeWithoutReview is { } outcome) return new(outcome, existing, fetched.HttpFailure);
        return await ReviewAndReplaceAsync(existing, fetched.Candidate!, token, confirm, requireCurrentReference: true);
    }

    internal async Task<ProfileDisplayRenameReceipt> RenameDisplayNameAsync(
        SubscriptionRecord existing, string expectedName, string name, CancellationToken token)
    {
        RequireLibraryReady();
        RequireCurrentProfileReference(existing);
        token.ThrowIfCancellationRequested();
        if (!ProfileDisplayRename.CanRename(existing))
            throw new InvalidOperationException(L.T(ProfileDisplayRename.LegacyIdentity));
        if (!ProfileDisplayRename.TryNormalize(name, out var normalized))
            throw new InvalidOperationException(L.T(ProfileDisplayRename.InvalidName));
        if (existing.Name != expectedName)
            throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));

        var publication = await ProfileEditPhases.RunAsync(ProfileEditPhase.Persistence,
            () => _libraryPublication.CommitAndPublishAsync<SubscriptionRecord>(async () =>
            {
                var changed = await Task.Run(() => _vault.RenameDisplayName(existing, expectedName, normalized, token), token);
                return changed ? new[] { existing } : Array.Empty<SubscriptionRecord>();
            }, current =>
            {
                RequireCurrentProfileReference(current);
                if (current.Name != expectedName)
                    throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
                current.PublishDisplayName(normalized);
            }), token);
        return new(publication.CommittedAdds == 1, publication.Presentation);
    }

    public async Task<ProfileRefreshResult> EditAsync(SubscriptionRecord existing, string name, string source, CancellationToken token,
        Func<SubscriptionRecord, SubscriptionRecord, Task<bool>> confirm) =>
        (await EditWithReportAsync(existing, name, source, token, confirm, requireCurrentReference: false)).Outcome;

    internal async Task<ProfileRefreshReceipt> EditWithReportAsync(
        SubscriptionRecord existing, string name, string source, CancellationToken token,
        Func<SubscriptionRecord, SubscriptionRecord, Task<bool>> confirm, bool requireCurrentReference, SubscriptionOptions? options = null)
    {
        RequireLibraryReady();
        if (requireCurrentReference) RequireCurrentProfileReference(existing);
        token.ThrowIfCancellationRequested();
        var remote = SubscriptionImporter.ResolveEditedRemoteSource(existing, source);
        var parsed = remote is not null
            ? await _importer.ImportUrlAsync(name, remote, token, options ?? existing.Options)
            : await _importer.ImportTextAsync(name, existing.Source, existing.ProviderYaml, token);
        return await ReviewAndReplaceAsync(existing, parsed, token, confirm, requireCurrentReference);
    }

    private async Task<ProfileRefreshReceipt> ReviewAndReplaceAsync(
        SubscriptionRecord existing, SubscriptionRecord parsed, CancellationToken token,
        Func<SubscriptionRecord, SubscriptionRecord, Task<bool>> confirm, bool requireCurrentReference, bool directImport = false)
    {
        token.ThrowIfCancellationRequested();
        RequireLibraryReady();
        if (requireCurrentReference) RequireCurrentProfileReference(existing);
        var reviewed = await ProfileEditPhases.RunAsync<(SubscriptionRecord Candidate, ProfileRefreshResult? Outcome)>(
            ProfileEditPhase.Review, async () =>
            {
                var candidate = SubscriptionReconciliation.PreserveNodeIds(existing, parsed);
                token.ThrowIfCancellationRequested();
                if (ProfileRefresh.SameContents(existing, candidate)) return (candidate, ProfileRefreshResult.Unchanged);
                if (!await confirm(existing, candidate)) return (candidate, ProfileRefreshResult.Declined);
                return (candidate, null);
            }, token);
        if (reviewed.Outcome is { } noWrite)
        {
            if (directImport && noWrite == ProfileRefreshResult.Unchanged)
            {
                // A no-op must not claim an external update is current.
                RequireLibraryReady();
                RequireCurrentProfileReference(existing);
                try { await Task.Run(() => _vault.RequireDirectImportCurrent(existing, token), token); }
                catch (OperationCanceledException) when (token.IsCancellationRequested) { throw; }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.Text.Json.JsonException
                    or System.Security.Cryptography.CryptographicException or System.ComponentModel.Win32Exception or OperationCanceledException)
                { throw new InvalidOperationException(L.T(DirectProfileImport.ConflictMessage)); }
                token.ThrowIfCancellationRequested();
                RequireLibraryReady();
                RequireCurrentProfileReference(existing);
            }
            // A same-content response updates only this live exact record's
            // volatile quota; it must not create a vault write or undo entry.
            if (noWrite == ProfileRefreshResult.Unchanged && reviewed.Candidate.ProviderUsage is not null)
            {
                token.ThrowIfCancellationRequested();
                RequireLibraryReady();
                if (requireCurrentReference) RequireCurrentProfileReference(existing);
                if (IsCurrentProfileReference(existing))
                {
                    existing.AcceptProviderUsageFrom(reviewed.Candidate);
                    SaveProviderUsage();
                }
            }
            return new(noWrite, existing);
        }
        var updated = reviewed.Candidate;
        token.ThrowIfCancellationRequested();
        RequireLibraryReady();
        if (requireCurrentReference) RequireCurrentProfileReference(existing);

        // Use the existing durable-publication gate for one reviewed replacement.
        // Once ReplaceReviewed acknowledges, always publish or hold the stale view.
        // Expected pre-ack write errors carry a local phase (not network) message.
        var publication = await ProfileEditPhases.RunAsync(ProfileEditPhase.Persistence,
            () => _libraryPublication.CommitAndPublishAsync<SubscriptionRecord>(async () =>
            {
                if (directImport)
                    await Task.Run(() => _vault.ReplaceImportedReviewed(existing, updated, token), token);
                else
                    await Task.Run(() => _vault.ReplaceReviewed(existing, updated), token);
                return new[] { updated };
            }, committed =>
            {
                if (directImport) RequireCurrentProfileReference(existing);
                ReplaceInCollection(committed);
            }), token);
        if (publication.Presentation != ArchivePresentation.Published && !directImport)
            throw new InvalidOperationException(L.T(ArchiveLibraryPublication.ReopenMessage));
        SaveProviderUsage();
        return new(ProfileRefreshResult.Updated, updated, Presentation: publication.Presentation);
    }

    public IReadOnlyList<string> UndoableSubscriptionIds => _vault.UndoableIds;

    internal Task<ArchiveImportOutcome> UndoSubscriptionAsync(SubscriptionRecord expected,
        SubscriptionChoice exitDraft, SubscriptionChoice chainDraft, IReadOnlyCollection<string> grouped, CancellationToken token)
    {
        RequireLibraryReady();
        token.ThrowIfCancellationRequested();
        RequireCurrentProfileReference(expected);
        var referenced = RoutesInUse.Where(route => route.Target.SubscriptionId == expected.Id && route.Target.NodeId is not null)
            .Select(route => route.Target.NodeId!).ToHashSet(StringComparer.Ordinal);
        if (NetworkOptions.ChainEntrySubscriptionId == expected.Id && NetworkOptions.ChainEntryNodeId is { } hop) referenced.Add(hop);
        if (exitDraft.SubscriptionId == expected.Id && exitDraft.NodeId is { } exit) referenced.Add(exit);
        if (chainDraft.SubscriptionId == expected.Id && chainDraft.NodeId is { } entry) referenced.Add(entry);
        referenced.UnionWith(grouped);
        if (NamedGroups is null) throw new InvalidOperationException(L.T("策略组存储无法验证，未覆盖原数据。"));
        referenced.UnionWith(NamedGroupProfileImpact.Nodes(NamedGroups.Groups,expected.Id));
        // Undo is a durable replacement, not just a UI edit. As with a
        // reviewed refresh, an acknowledged write must publish or hold the
        // complete library; never silently leave a usable stale view.
        return ProfileEditPhases.RunAsync(ProfileEditPhase.Persistence,
            () => _libraryPublication.CommitAndPublishAsync<SubscriptionRecord>(async () =>
            {
                RequireCurrentProfileReference(expected);
                var restored = await Task.Run(() => _vault.UndoReviewed(expected, referenced, token), token);
                return new[] { restored };
            }, restored =>
            {
                RequireCurrentProfileReference(expected);
                ReplaceInCollection(restored);
            }), token);
    }

    public async Task AddOrReplaceRouteAsync(WindowsAppRoute route)
    {
        RequireLibraryReady();
        var normalized = ProcessRuleCompiler.NormalizeForSave(route, Subscriptions, ResolveNamedTarget(route.Target));
        await _routeEdits.SetAsync(normalized);
    }

    internal Task<bool> ReplaceExactSavedRouteAsync(WindowsAppRoute expected, int mode,
        SubscriptionRecord? subscription, ProxyNode? node, NamedExitGroup? named = null) =>
        _routeEdits.ReplaceExactAsync(expected, rules =>
            SavedRouteEditor.TryReplacement(expected, rules, mode, subscription, node, Subscriptions, out var replacement, named, NamedGroups?.Groups)
                ? ProcessRuleCompiler.NormalizeForSave(replacement, Subscriptions, ResolveNamedTarget(replacement.Target)) : null);

    public Task<bool> RemoveRouteAsync(string processName) => _routeEdits.RemoveAsync(processName);
    internal Task<bool> RemoveExactRouteAsync(WindowsAppRoute expected) => _routeEdits.RemoveExactAsync(expected);

    private readonly CoreNodeScreen _nodeScreen = new();

    /// <summary>Nodes that the last connection left out because the core refuses them.</summary>
    internal string? ConnectionNotice { get; private set; }

    public async Task ConnectAsync(string subscriptionId, string? nodeId, CancellationToken cancellationToken)
    {
        RequireLibraryReady();
        await _connectionGate.WaitAsync(cancellationToken);
        long? attempt = null;
        var recovery = ConnectionRecoveryKind.NotNeeded;
        try
        {
            // The collections belong to the UI thread, which is where the gate wait resumed. Take immutable
            // snapshots now: every continuation after the first ConfigureAwait(false) runs on a worker.
            var subscriptions = Subscriptions.ToArray();
            var routes = AppRoutes.ToArray();
            var options = NetworkOptions;
            if (IsConnected) return;
            attempt = ConnectionAttempts.Begin(options.RoutingMode, options.EnableTun, options.UseSystemProxy);
            ConnectionNotice = null;
            // The presentation is captured from precisely these builder inputs,
            // not from controls that may change during startup or while connected.
            var appliedExit = options.RoutingMode != RoutingMode.Direct &&
                NamedExitGroupGraph.SelectedGroup(subscriptionId) is { } groupId
                ? DashboardExitSelection.Named(options.EnableTun,options.UseSystemProxy,groupId,options.NamedGroups,subscriptions)
                : DashboardExitSelection.Capture(options.RoutingMode, options.EnableTun,
                    subscriptions, subscriptionId, nodeId) with { UsesSystemProxy = options.UseSystemProxy, SubsetMemberIds = options.DefaultGroupNodeIds.ToArray() };
            // A changed/missing named group or active route is rejected before
            // old runtime teardown and cannot expand to ordinary Automatic.
            if (options.RoutingMode != RoutingMode.Direct)
            {
                if (options.NamedGroups.Count>0 && !ReferenceEquals(options.NamedGroups,NamedGroups?.Groups))
                    throw new InvalidDataException(L.T("策略组已变化，请重新打开后再连接。"));
                _ = NamedExitGroupGraph.ForConnection(subscriptions,routes,subscriptionId,options);
            }
            MihomoConfigBuilder.ValidateDnsOptions(options);
            ConnectionAttempts.Progress(attempt.Value, ConnectionAttemptPhase.RetirePrevious);
            recovery = ConnectionRecoveryKind.CorePending;
            await StopCoreAsync().ConfigureAwait(false);
            recovery = ConnectionRecoveryKind.ProxyPending;
            _systemProxy.Recover();
            recovery = ConnectionRecoveryKind.NotNeeded;
            try
            {
                lock (_networkEvidenceGate)
                {
                    Health = ConnectionHealthState.Unchecked;
                    Status = options.Capture.StartupKey;
                }
                // The UI must see the current startup phase while the actual
                // builder/ready wait is pending, not only after core startup.
                StatusChanged?.Invoke(this, EventArgs.Empty);
                cancellationToken.ThrowIfCancellationRequested();
                var executable = FindMihomo();
                ConnectionAttempts.Progress(attempt.Value, ConnectionAttemptPhase.ScreenNodes);
                var screened = await Task.Run(() => _nodeScreen.ApplyAsync(executable,
                    () => RuntimeSession.Reserve(Path.Combine(_dataDirectory, "runtime-sessions")),
                    subscriptions, routes, subscriptionId, nodeId, options, cancellationToken), cancellationToken);
                if (options.EnableTun)
                {
                    ConnectionAttempts.Progress(attempt.Value, ConnectionAttemptPhase.ServiceAdmission);
                    BrokerClient broker;
                    try
                    {
                        var installation = await Task.Run(() => BrokerInstallation.Inspect(AppContext.BaseDirectory), cancellationToken);
                        broker = await BrokerClient.ConnectAsync(installation.ServiceExecutable, cancellationToken).ConfigureAwait(false);
                    }
                    catch (Exception error) when (error is IOException or UnauthorizedAccessException or
                        System.ComponentModel.Win32Exception or TimeoutException)
                    {
                        throw new IOException(L.T("W-S01：无法连接受保护的核心服务。请重新运行 Weave 安装程序，完成服务安装后重试。"), error);
                    }
                    _broker = broker;
                    ConnectionAttempts.Progress(attempt.Value, ConnectionAttemptPhase.ServiceStart);
                    broker.Exited += (_, _) => CoreExited(broker);
                    var profile = BrokerProfile.FromLocal(screened.Subscriptions, screened.Routes, subscriptionId, nodeId, screened.Options);
                    BrokerRuntimeInfo runtime;
                    try { runtime = await broker.StartAsync(profile, cancellationToken).ConfigureAwait(false); }
                    catch (BrokerRequestException error)
                    { throw new IOException(error.Code switch
                        {
                            "invalid-profile" => L.T("W-S03：订阅或路由配置未通过核心服务校验。请检查节点协议及选项，更新订阅后重试。"),
                            "timeout" => L.T("W-S04：核心服务启动超时。请检查其他 VPN 占用的 TUN 和 IPv4/IPv6 适配器状态后重试。"),
                            _ => L.T("W-S02：核心服务未能启动连接。请检查订阅、路由设置和其他客户端的 TUN 状态。"),
                        }, error); }
                    PublishActiveConnection(new(runtime.MixedPort, true, screened.SavedCounts(runtime.ProviderNodeCounts)) { TunIpv6 = broker.TunIpv6, UseSystemProxy = options.UseSystemProxy }, appliedExit);
                }
                else
                {
                    ConnectionAttempts.Progress(attempt.Value, ConnectionAttemptPhase.LocalValidate);
                    if (executable is null) throw new FileNotFoundException(L.T("未找到 mihomo.exe。请将它放到 Windows 发行包的 runtime 目录，或设置 WEAVE_MIHOMO_PATH。"));
                    _runtimeSession = RuntimeSession.Reserve(Path.Combine(_dataDirectory, "runtime-sessions"));
                    var bundle = await Task.Run(() => _configBuilder.Build(screened.Subscriptions, screened.Routes, subscriptionId, nodeId,
                        screened.Options, _runtimeSession.DirectoryPath), cancellationToken);
                    var process = new MihomoProcess(executable);
                    _process = process;
                    process.Exited += (_, _) => CoreExited(process);
                    var validation = await process.ValidateConfigAsync(bundle, cancellationToken).ConfigureAwait(false);
                    if (!validation.IsValid) throw new InvalidDataException(L.F($"Mihomo 配置校验失败：{validation.Diagnostics}"));
                    ConnectionAttempts.Progress(attempt.Value, ConnectionAttemptPhase.LocalStart);
                    await process.StartAsync(bundle, cancellationToken).ConfigureAwait(false);
                    PublishActiveConnection(new(bundle.MixedPort, false, screened.SavedCounts(bundle.ProviderNodeCounts)) { UseSystemProxy = options.UseSystemProxy }, appliedExit);
                }
                ConnectionNotice = screened.Notice;
                if (!IsConnected) throw new IOException(L.T("核心在启动时退出，请检查权限及配置。"));
                var endpoint = ActiveConnection ?? throw new IOException(L.T("当前连接已失效，请重新连接"));
                // These are the same exact UI snapshots handed to both builders.
                // Publish only the provider identities the actual session reports.
                _nodeProbeSession.Publish(endpoint, subscriptions);
                // HKCU and its encrypted recovery record remain owned by the original user.
                if (endpoint.UseSystemProxy) ConnectionAttempts.Progress(attempt.Value, ConnectionAttemptPhase.SystemProxy);
                endpoint.Capture.ApplySystemProxy(endpoint.MixedPort, _systemProxy.Enable);
                if (!IsConnected) throw new IOException(L.T("内核在应用系统设置时退出，已取消连接"));
                ConnectionAttempts.Progress(attempt.Value, ConnectionAttemptPhase.HealthCheck);
                var check = BeginStartupHealthCheck(endpoint, cancellationToken);
                StatusChanged?.Invoke(this, EventArgs.Empty);
                // If a notification or concurrent network event already
                // retired this exact revision, its scheduled owner will check
                // the new evidence. Do not start a known obsolete check.
                if (TryUseStartupHealthEvidence(check, options, null, cancellationToken))
                {
                    var checkedHealth = await ConnectionHealth.CheckAsync(endpoint, cancellationToken, HealthProbeKey.Value).ConfigureAwait(false);
                    if (TryUseStartupHealthEvidence(check, options, checkedHealth, cancellationToken))
                        StatusChanged?.Invoke(this, EventArgs.Empty);
                }
                ConnectionAttempts.Finish(attempt.Value, Health switch
                {
                    ConnectionHealthState.Reachable => ConnectionAttemptOutcome.Reachable,
                    ConnectionHealthState.ProxyUnconfirmed => ConnectionAttemptOutcome.ProxyUnconfirmed,
                    ConnectionHealthState.TunUnconfirmed => ConnectionAttemptOutcome.TunUnconfirmed,
                    _ => ConnectionAttemptOutcome.NetworkUnconfirmed
                });
            }
            catch
            {
                // This operation owns both cleanup and its final recovery
                // outcome. A synchronous child exit must not report/retry a
                // different outcome while deliberate cleanup is in flight.
                using var recoveryOwner = _coreExitRecovery.BeginExplicit();
                lock (_networkEvidenceGate)
                {
                    Interlocked.Increment(ref _networkRevision);
                    Health = ConnectionHealthState.Unchecked;
                    Status = "启动失败";
                }
                recovery = ConnectionRecoveryKind.CorePending;
                var recoveryError = TryRecoverProxy();
                try
                {
                    await StopCoreAsync().ConfigureAwait(false);
                    // A failed first notification can leave a recovery record
                    // even after registry restoration. Retry at most once,
                    // after termination is confirmed, using the final result.
                    if (recoveryError is not null) recoveryError = TryRecoverProxy();
                    recovery = recoveryError is null ? ConnectionRecoveryKind.Complete : ConnectionRecoveryKind.ProxyPending;
                    lock (_networkEvidenceGate)
                        Status = recoveryError is null ? "启动失败" : "核心已停止；系统代理恢复失败，请在 Windows 设置中检查";
                }
                catch { lock (_networkEvidenceGate) Status = "核心停止尚未确认，请检查服务状态"; throw; }
                finally { StatusChanged?.Invoke(this, EventArgs.Empty); }
                throw;
            }
        }
        catch (Exception error)
        {
            if (attempt is { } owned)
            {
                var evidence = ConnectionAttemptJournal.Classify(error);
                ConnectionAttempts.Finish(owned,
                    error is OperationCanceledException && evidence.Failure != ConnectionFailureKind.Timeout
                        ? ConnectionAttemptOutcome.CancelledOrDeadline : ConnectionAttemptOutcome.Failed,
                    error is OperationCanceledException && evidence.Failure != ConnectionFailureKind.Timeout
                        ? ConnectionFailureKind.None : evidence.Failure, evidence.Readiness, recovery);
            }
            throw;
        }
        finally { _connectionGate.Release(); }
    }

    private DiagnosticEvidenceIdentity BeginStartupHealthCheck(ConnectionEndpoint endpoint, CancellationToken token)
    {
        var exitMessage = L.T("核心在启动时退出，请检查权限及配置。");
        while (true)
        {
            token.ThrowIfCancellationRequested();
            var revision = Interlocked.Read(ref _networkRevision);
            var connected = IsConnected; // native readiness is outside the evidence lock
            lock (_networkEvidenceGate)
            {
                token.ThrowIfCancellationRequested();
                if (revision != Interlocked.Read(ref _networkRevision)) continue;
                if (!connected || !ReferenceEquals(endpoint, ActiveConnection))
                    throw new IOException(exitMessage);
                Health = ConnectionHealthState.Checking;
                Status = "正在核验网络";
                return new(endpoint, revision);
            }
        }
    }

    // Validate immediately before requesting health and again before publishing.
    // Comparing and writing are serialized with observed exit/invalidation.
    // No native readiness, OS operation, await or event callback under the lock.
    private bool TryUseStartupHealthEvidence(DiagnosticEvidenceIdentity check, WindowsNetworkOptions options,
        ConnectionHealthState? result, CancellationToken token)
    {
        var exitMessage = L.T("核心在启动时退出，请检查权限及配置。");
        while (true)
        {
            token.ThrowIfCancellationRequested();
            var observedRevision = Interlocked.Read(ref _networkRevision);
            var connected = IsConnected;
            lock (_networkEvidenceGate)
            {
                token.ThrowIfCancellationRequested();
                if (observedRevision != Interlocked.Read(ref _networkRevision)) continue;
                var endpoint = ActiveConnection;
                if (!connected || !ReferenceEquals(endpoint, check.Bundle))
                    throw new IOException(exitMessage);
                if (!check.Matches(endpoint, observedRevision, connected)) return false;
                if (result is { } health)
                {
                    Health = health;
                    Status = health != ConnectionHealthState.Reachable ? "内核运行中 · 网络待确认" :
                        options.RoutingMode == RoutingMode.Direct ? "直连 · 不经过代理节点" :
                        options.Capture.ConnectedKey;
                }
                return true;
            }
        }
    }

    /// <summary>Without this, signing out or shutting down leaves Windows pointing at a port that is gone after the next start.</summary>
    internal void RestoreSystemProxy() => TryRecoverProxy();

    private Exception? TryRecoverProxy()
    {
        try { _systemProxy.Recover(); return null; }
        catch (Exception error) { return error; }
    }

    private void CoreExited(object owner)
    {
        // Unexpected exit retains the existing immediate recovery path.
        // This fence is separate from the evidence lock; deliberate stop
        // waits for any recovery already in progress before claiming it.
        var handled = _coreExitRecovery.TryUnexpected(() =>
        {
            if (!ReferenceEquals(_broker, owner) && !ReferenceEquals(_process, owner)) return false;
            lock (_networkEvidenceGate)
            {
                Interlocked.Increment(ref _networkRevision);
                Health = ConnectionHealthState.Unchecked;
                Status = "核心已停止";
            }
            if (TryRecoverProxy() is not null)
            {
                lock (_networkEvidenceGate)
                    Status = "核心已停止；系统代理恢复失败，请在 Windows 设置中检查";
            }
            return true;
        });
        if (!handled) return;
        StatusChanged?.Invoke(this, EventArgs.Empty);
        CoreLost?.Invoke(this, EventArgs.Empty);
    }

    private async Task StopCoreAsync()
    {
        _nodeProbeSession.Retire();
        _dashboardExit.Retire();
        ActiveConnection = null;
        var broker = _broker;
        if (broker is not null)
        {
            try { if (broker.IsReady) await broker.StopAsync(CancellationToken.None).ConfigureAwait(false); }
            finally
            {
                await broker.DisposeAsync().ConfigureAwait(false);
                _broker = null;
            }
        }
        var process = _process;
        if (process is not null)
        {
            // Retain its handle and files if process termination cannot be confirmed.
            await process.DisposeAsync().ConfigureAwait(false);
            _process = null;
        }
        await CleanupRuntimeAsync().ConfigureAwait(false);
    }

    public async Task DisconnectAsync()
    {
        await _connectionGate.WaitAsync();
        try
        {
            using var recoveryOwner = _coreExitRecovery.BeginExplicit();
            _previewConnected = false;
            Interlocked.Increment(ref _networkRevision);
            var recoveryError = TryRecoverProxy();
            Health = ConnectionHealthState.Unchecked;
            try
            {
                await StopCoreAsync().ConfigureAwait(false);
                if (recoveryError is not null) recoveryError = TryRecoverProxy();
                Status = recoveryError is null ? "未连接" : "核心已停止；系统代理恢复失败，请在 Windows 设置中检查";
            }
            catch { Status = "核心停止尚未确认，请检查服务状态"; throw; }
            finally { StatusChanged?.Invoke(this, EventArgs.Empty); }
            if (recoveryError is not null) throw new IOException(L.T("内核已停止，但系统代理恢复失败；请检查 Windows 代理设置。恢复记录已保留。"), recoveryError);
        }
        finally { _connectionGate.Release(); }
    }

    internal bool CanProbeSubscription(ConnectionEndpoint expected, SubscriptionRecord record) =>
        IsConnected && ReferenceEquals(expected, ActiveConnection) && _nodeProbeSession.Includes(expected, record) &&
        IsConnected && ReferenceEquals(expected, ActiveConnection);

    public Task<int?> ProbeNodeAsync(ConnectionEndpoint expected, SubscriptionRecord record, string nodeName, CancellationToken token) =>
        ProbeNodeAsync(expected, record, nodeName, NetworkRevision, token);

    internal Task<int?> ProbeNodeAsync(ConnectionEndpoint expected, SubscriptionRecord record, string nodeName, long revision, CancellationToken token)
    {
        return _nodeProbeSession.ReadForRevisionAsync(expected, record, revision, () => NetworkRevision,
            () => IsConnected && ReferenceEquals(expected, ActiveConnection),
            async ct =>
            {
                var broker = _broker;
                var process = _process;
                if (NetworkRevision != revision || !CanProbeSubscription(expected, record) || NetworkRevision != revision)
                    throw new IOException(L.T("当前连接已失效，请重新连接"));
                ct.ThrowIfCancellationRequested();
                if (broker is not null) return await broker.ProbeNodeAsync(nodeName, ct).ConfigureAwait(false);
                var core = process ?? throw new IOException(L.T("当前连接已失效，请重新连接"));
                try { return await core.ProbeNodeAsync(nodeName, ct).ConfigureAwait(false); }
                catch (ObjectDisposedException ex) { throw new IOException(L.T("当前连接已失效，请重新连接"), ex); }
            }, token);
    }

    internal bool CanReadDefaultAutomaticMember(ConnectionEndpoint endpoint, long revision)
    {
        var identity = new DiagnosticEvidenceIdentity(endpoint, revision);
        return !IsPreviewSession && endpoint.MixedPort is > 0 and <= 65535 &&
            !DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, identity, () => NetworkRevision,
                () => ActiveConnection, () => IsConnected && !IsPreviewSession) &&
            AutomaticMemberSample.Eligible(_dashboardExit.Resolve(true, endpoint, false, null)) &&
            ReferenceEquals(endpoint, ActiveConnection) && NetworkRevision == revision;
    }

    internal Task<AutomaticMemberSample?> ReadDefaultAutomaticMemberAsync(ConnectionEndpoint endpoint, long revision, CancellationToken token)
    {
        var broker = _broker;
        var process = _process;
        bool Current() => ReferenceEquals(broker, _broker) && ReferenceEquals(process, _process) &&
            (broker is not null || process is not null) && CanReadDefaultAutomaticMember(endpoint, revision);
        return AutomaticMemberSample.ReadAsync(_dashboardExit.Resolve(true, endpoint, false, null), Current,
            ct => broker is not null ? broker.ReadDefaultAutomaticMemberAsync(ct) : process!.ReadDefaultAutomaticMemberAsync(ct), token);
    }

    public async Task<(long Down, long Up)> ReadTrafficAsync(ConnectionEndpoint expected, CancellationToken token)
    {
        var frame = await ReadTrafficFrameAsync(expected, token).ConfigureAwait(false);
        return (frame.Down, frame.Up);
    }

    public async Task<TrafficRateFrame> ReadTrafficFrameAsync(ConnectionEndpoint expected, CancellationToken token)
    {
        var broker = _broker;
        var process = _process;
        if (!ReferenceEquals(expected, ActiveConnection) || !IsConnected || (broker is null && process is null))
            throw new IOException(L.T("当前连接已失效，请重新连接"));
        var frame = broker is null ? await process!.ReadTrafficFrameAsync(token).ConfigureAwait(false)
            : await broker.ReadTrafficFrameAsync(token).ConfigureAwait(false);
        if (!ReferenceEquals(expected, ActiveConnection) || !IsConnected)
            throw new IOException(L.T("当前连接已失效，请重新连接"));
        return frame;
    }

    public async Task<ConnectionSnapshot> ListConnectionsAsync(ConnectionEndpoint expected, CancellationToken token, bool includeApps = false)
    {
        var broker = _broker;
        var process = _process;
        if (!ReferenceEquals(expected, ActiveConnection) || !IsConnected || (broker is null && process is null))
            throw new IOException(L.T("当前连接已失效，请重新连接"));
        var snapshot = broker is null ? await process!.ListConnectionsAsync(token, includeApps).ConfigureAwait(false)
            : await broker.ListConnectionsAsync(token, includeApps).ConfigureAwait(false);
        if (!ReferenceEquals(expected, ActiveConnection)) throw new IOException(L.T("当前连接已失效，请重新连接"));
        return snapshot;
    }

    public async Task CloseConnectionAsync(ConnectionEndpoint expected, long revision, Guid id, CancellationToken token)
    {
        var owner = new DiagnosticEvidenceIdentity(expected, revision);
        var admitted = await ConnectionCloseDispatch.TryDispatchAsync(_connectionGate, owner,
            () => NetworkRevision, () => ActiveConnection, () => IsConnected && !IsPreviewSession, async ct =>
        {
            if (_broker is { } broker) await broker.CloseConnectionAsync(id, ct).ConfigureAwait(false);
            else if (_process is { } process) await process.CloseConnectionAsync(id, ct).ConfigureAwait(false);
            else throw new IOException(L.T("当前连接已失效，请重新连接"));
        }, token).ConfigureAwait(false);
        if (!admitted) throw new IOException(L.T("当前连接已失效，请重新连接"));
    }

    public void InvalidateNetworkEvidence() => InvalidateNetworkEvidence(null);

    internal DiagnosticEvidenceIdentity? InvalidateNetworkEvidence(ConnectionEndpoint? expected)
    {
        // IsConnected may inspect the broker or OS process. Read it outside the
        // evidence lock and retry a changed snapshot before publishing.
        DiagnosticEvidenceIdentity? lease;
        while (true)
        {
            var revision = Interlocked.Read(ref _networkRevision);
            var endpoint = ActiveConnection;
            var connected = IsConnected;
            lock (_networkEvidenceGate)
            {
                if (revision != Interlocked.Read(ref _networkRevision) || !ReferenceEquals(endpoint, ActiveConnection))
                    continue;
                if (expected is not null && !ReferenceEquals(expected, endpoint)) return null;
                var invalidatedRevision = Interlocked.Increment(ref _networkRevision);
                if (!connected) return null;
                Health = ConnectionHealthState.Unchecked;
                Status = "网络已变化，等待重新确认";
                lease = endpoint is { MixedPort: > 0 and <= 65535 } && !IsPreviewSession
                    ? new(endpoint, invalidatedRevision) : null;
                break;
            }
        }
        StatusChanged?.Invoke(this, EventArgs.Empty);
        return lease;
    }

    internal DiagnosticEvidenceIdentity? CaptureNetworkEvidence()
    {
        while (true)
        {
            var revision = Interlocked.Read(ref _networkRevision);
            var endpoint = ActiveConnection;
            var connected = IsConnected;
            lock (_networkEvidenceGate)
            {
                if (revision != Interlocked.Read(ref _networkRevision) || !ReferenceEquals(endpoint, ActiveConnection))
                    continue;
                return connected && !IsPreviewSession && endpoint is { MixedPort: > 0 and <= 65535 }
                    ? new(endpoint, revision) : null;
            }
        }
    }

    internal bool IsCurrentNetworkEvidence(DiagnosticEvidenceIdentity lease) =>
        !DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, lease, () => NetworkRevision,
            () => ActiveConnection, () => IsConnected && !IsPreviewSession);

    public Task RecheckAsync(CancellationToken token) => RecheckAsync(token, null);

    internal async Task RecheckAsync(CancellationToken token, DiagnosticEvidenceIdentity? expected)
    {
        await _connectionGate.WaitAsync(token);
        try
        {
            token.ThrowIfCancellationRequested();
            var revision = Interlocked.Read(ref _networkRevision);
            var bundle = ActiveConnection;
            var connected = IsConnected;
            lock (_networkEvidenceGate)
            {
                token.ThrowIfCancellationRequested();
                if (!connected || bundle is null || !ReferenceEquals(bundle, ActiveConnection) ||
                    revision != Interlocked.Read(ref _networkRevision) ||
                    (expected is not null && (IsPreviewSession || !expected.Matches(bundle, revision, connected)))) return;
                Health = ConnectionHealthState.Checking;
                Status = "正在核验网络";
            }
            try
            {
                StatusChanged?.Invoke(this, EventArgs.Empty);
                var result = await ConnectionHealth.CheckAsync(bundle, token, HealthProbeKey.Value).ConfigureAwait(false);
                token.ThrowIfCancellationRequested();
                connected = IsConnected;
                lock (_networkEvidenceGate)
                {
                    token.ThrowIfCancellationRequested();
                    if (!connected || !ReferenceEquals(bundle, ActiveConnection) || revision != Interlocked.Read(ref _networkRevision)) return;
                    Health = result;
                    Status = result == ConnectionHealthState.Reachable ? "网络连通性已确认" : "内核运行中 · 网络待确认";
                }
                StatusChanged?.Invoke(this, EventArgs.Empty);
            }
            catch
            {
                // Cancellation or a failed checker is not a live checking operation.
                // Never retire a newer endpoint/network revision's state.
                try
                {
                    connected = IsConnected;
                    var retired = false;
                    lock (_networkEvidenceGate)
                    {
                        if (connected && ReferenceEquals(bundle, ActiveConnection) &&
                            revision == Interlocked.Read(ref _networkRevision) && Health == ConnectionHealthState.Checking)
                        {
                            Health = ConnectionHealthState.Unchecked;
                            Status = "内核运行中 · 网络待确认";
                            retired = true;
                        }
                    }
                    if (retired) StatusChanged?.Invoke(this, EventArgs.Empty);
                }
                catch (Exception error)
                {
                    // Do not replace the original cancellation/checker error if
                    // reading the current lease or notifying observers itself fails.
                    System.Diagnostics.Debug.WriteLine("Network recheck retirement failed: " + error.GetType().Name);
                }
                throw;
            }
        }
        finally { _connectionGate.Release(); }
    }

    public async ValueTask DisposeAsync()
    {
        await DisconnectAsync().ConfigureAwait(false);
        await _routeEdits.DrainAsync().ConfigureAwait(false);
        _importer.Dispose();
    }

    private async Task CleanupRuntimeAsync()
    {
        var session = _runtimeSession;
        _runtimeSession = null;
        if (session is null) return;
        await Task.Run(() =>
        {
            try { _runtimeCleanupPending |= !session.CleanupAfterCoreExit(); }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { _runtimeCleanupPending = true; }
            finally { session.Dispose(); }
        });
    }

    private SubscriptionRecord PreserveIdentity(SubscriptionRecord record)
    {
        var old = Subscriptions.FirstOrDefault(item => item.Id == record.Id || (item.Source == record.Source &&
            (record.Source.StartsWith("https://", StringComparison.OrdinalIgnoreCase) || item.Name == record.Name)));
        if (old is null) return record;
        return SubscriptionReconciliation.PreserveNodeIds(old, record);
    }

    private static string? FindMihomo()
    {
        var candidates = new[]
        {
            Environment.GetEnvironmentVariable("WEAVE_MIHOMO_PATH"),
            Path.Combine(AppContext.BaseDirectory, "runtime", "mihomo.exe"),
            Path.Combine(AppContext.BaseDirectory, "mihomo.exe"),
        };
        return candidates.FirstOrDefault(path => !string.IsNullOrWhiteSpace(path) && File.Exists(path));
    }

    // Raised synchronously around existing-record publication on the UI thread,
    // after the durable write. The view can restore identities before returning.
    internal event Action? SubscriptionReplacing;
    internal event Action? SubscriptionReplaced;

    private void ReplaceInCollection(SubscriptionRecord record)
    {
        var old = Subscriptions.FirstOrDefault(item => item.Id == record.Id);
        if (old is not null)
        {
            var index = Subscriptions.IndexOf(old);
            SubscriptionReplacing?.Invoke();
            try { Subscriptions[index] = record; }
            finally { SubscriptionReplaced?.Invoke(); }
        }
        else
        {
            Subscriptions.Add(record);
        }
    }
}
