using System.Collections.ObjectModel;
using Weave.Windows.Core;

namespace Weave.Windows;

internal sealed partial class WeaveAppModel : IAsyncDisposable
{
#if WEAVE_SCENE_OWNER_PROBE
#else
    private readonly string _dataDirectory = AppPaths.DataRoot;
#endif
    private volatile bool _previewConnected;
    private readonly SubscriptionVault _vault;
    private readonly AppRouteStore _routeStore;
    private readonly SubscriptionImporter _importer;
#if WEAVE_SCENE_OWNER_PROBE
#else
    private readonly MihomoConfigBuilder _configBuilder = new();
    private readonly WindowsSystemProxy _systemProxy;
#endif
    private MihomoProcess? _process;
    private BrokerClient? _broker;
#if WEAVE_SCENE_OWNER_PROBE
#else
    private RuntimeSession? _runtimeSession;
#endif
    private volatile bool _runtimeCleanupPending;
    public ConnectionEndpoint? ActiveConnection { get; private set; }
    private volatile ConnectionHealthState _health;
    public ConnectionHealthState Health { get => _health; private set => _health = value; }
    private readonly SemaphoreSlim _connectionGate = new(1, 1);
    private readonly SemaphoreSlim _routeSaveGate = new(1, 1);
    private long _routeSaveVersion;
    private long _networkRevision;
    public long NetworkRevision => Interlocked.Read(ref _networkRevision);
    /// <summary>May be raised on a worker thread; subscribers must marshal to the UI thread.</summary>
    public event EventHandler? StatusChanged;
    public WindowsNetworkOptions NetworkOptions { get; set; } = new();

#if WEAVE_SCENE_OWNER_PROBE
    // Probe build only. It cannot initialize real data, registry/DPAPI, or an
    // HTTP client. Null is rejected before assigning any collaborator.
    private WeaveAppModel(SceneFixtureEffects effects)
    {
        ArgumentNullException.ThrowIfNull(effects);
        _sceneFixtureEffects = effects;
        _broker = null;
        _process = null;
        _runtimeCleanupPending = false;
        _importer = null!;
        _vault = null!;
        _routeStore = null!;
    }

#else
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
        _vault = new SubscriptionVault(
            Path.Combine(_dataDirectory, "subscriptions.bin"),
            new WindowsDpapiProtector());
        _routeStore = new AppRouteStore(
            Path.Combine(_dataDirectory, "app-routes.bin"),
            new WindowsDpapiProtector());
    }

#endif
    public ObservableCollection<SubscriptionRecord> Subscriptions { get; } = new();

    public ObservableCollection<WindowsAppRoute> AppRoutes { get; } = new();

#if WEAVE_SCENE_OWNER_PROBE
    public bool IsConnected => Volatile.Read(ref _sceneFixtureConnected);
#else
    public bool IsConnected => _previewConnected || _broker?.IsReady == true || _process?.IsReady == true;
#endif

    /// <summary>Preview only (WEAVE_PREVIEW_STATE=connected): shows the connected UI without a core. Cleared by disconnecting.</summary>
    public bool IsPreviewSession => _previewConnected;

    internal void EnterPreviewConnected()
    {
        _previewConnected = true;
        Health = ConnectionHealthState.Reachable;
        ActiveConnection = new(0, false, new Dictionary<string, int>());
        Status = "已连接 · 系统代理";
    }

    /// <summary>Preview only: adds synthetic subscriptions to the in-memory list. Never touches the vault.</summary>
    internal void AddPreviewSubscriptions(IEnumerable<SubscriptionRecord> records)
    {
        foreach (var record in records) Subscriptions.Add(record);
        Status = "未连接";
    }

    public SessionEventJournal SessionEvents { get; } = new();
    private volatile string _status = "未连接";
    public string Status { get => L.T(_status) + (_runtimeCleanupPending ? " · " + L.T("会话配置尚未清理") : ""); private set { _status = value; if (!_previewConnected) SessionEvents.Record(value); } }

    /// <summary>Registry recovery, DPAPI and vault reads run on a worker; only the collections are filled on the caller's (UI) thread.</summary>
#if WEAVE_SCENE_OWNER_PROBE
    public Task LoadAsync(CancellationToken token = default) => Task.FromException(new NotSupportedException());

#else
    public async Task LoadAsync(CancellationToken token = default)
    {
        var loaded = await Task.Run(() =>
        {
            _systemProxy.Recover();
            var retained = RuntimeSession.Recover(Path.Combine(_dataDirectory, "runtime-sessions")).Retained > 0;
            return (Retained: retained, Subscriptions: _vault.List(), Routes: _routeStore.Load());
        }, token);
        _runtimeCleanupPending = loaded.Retained;
        Subscriptions.Clear();
        AppRoutes.Clear();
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

#endif
    public async Task<SubscriptionRecord> ImportTextAsync(string name, string source, string payload, CancellationToken cancellationToken = default)
    {
        var record = await _importer.ImportTextAsync(name, source, payload, cancellationToken);
        return await StoreImportedAsync(record, cancellationToken);
    }

    public async Task<SubscriptionRecord> ImportUrlAsync(string name, string source, CancellationToken cancellationToken)
    {
        var record = await _importer.ImportUrlAsync(name, source, cancellationToken);
        return await StoreImportedAsync(record, cancellationToken);
    }

    public async Task<SubscriptionRecord> ImportFileAsync(string name, string path, CancellationToken cancellationToken = default)
    {
        var record = await _importer.ImportFileAsync(name, path, cancellationToken);
        return await StoreImportedAsync(record, cancellationToken);
    }

    // Runs on the UI thread (callers await without ConfigureAwait(false)): identity lookup and the collection are UI-owned.
    // Cancellation is honoured up to the vault write; once the write starts it is allowed to finish.
    private async Task<SubscriptionRecord> StoreImportedAsync(SubscriptionRecord imported, CancellationToken cancellationToken)
    {
        var record = PreserveIdentity(imported);
        cancellationToken.ThrowIfCancellationRequested();
        await Task.Run(() => _vault.Upsert(record));
        ReplaceInCollection(record);
        return record;
    }

    public async Task<IReadOnlyList<SubscriptionRecord>> StoreReceivedSubscriptionsAsync(
        IReadOnlyList<TransferSubscription> items, CancellationToken cancellationToken = default)
    {
        // Parse every selected subscription before the single atomic vault write.
        var parsed = new List<SubscriptionRecord>(items.Count);
        foreach (var item in items)
            parsed.Add(await _importer.ImportTextAsync(item.Name, item.Source, item.Payload, cancellationToken));
        var merged = parsed.Select(PreserveIdentity).ToArray();
        if (merged.Select(item => item.Id).Distinct().Count() != merged.Length)
            throw new InvalidDataException(L.T("传输包包含重复订阅，请在发送端分别选择"));
        cancellationToken.ThrowIfCancellationRequested();
        await Task.Run(() => _vault.Merge(merged, cancellationToken), cancellationToken);
        return merged;
    }

    // Only after StoreReceivedSubscriptionsAsync returns a durable batch; caller owns
    // the UI thread and can snapshot its latest selections immediately before publication.
    public void PublishStoredTransfer(IReadOnlyList<SubscriptionRecord> stored)
    {
        foreach (var record in stored) ReplaceInCollection(record);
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

    private void EnsureSubscriptionCanBeRemoved(string id)
    {
        if (AppRoutes.Any(route => route.Target.SubscriptionId == id))
            throw new InvalidOperationException(L.T("请先删除引用此订阅的应用分流，避免应用意外改走其他出口。"));
    }

    private void RemoveFromCollection(string id)
    {
        var item = Subscriptions.FirstOrDefault(subscription => subscription.Id == id);
        if (item is not null) Subscriptions.Remove(item);
    }

    // Called on the UI thread: persist first, then notify on the existing object to
    // avoid resetting the selected subscription, fixed exit, or measured node rows.
    public async Task<bool> RenameSubscriptionAsync(SubscriptionRecord existing, string name, CancellationToken token)
    {
        var current = Subscriptions.FirstOrDefault(item => item.Id == existing.Id);
        if (!ReferenceEquals(current, existing))
            throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
        var persistedName = await _vault.RenameAsync(existing, name, token);
        if (persistedName is null) return false;
        existing.Name = persistedName;
        return true;
    }

    public async Task<ProfileRefreshResult> EditAsync(SubscriptionRecord existing, string name, string source, CancellationToken token,
        Func<SubscriptionRecord, SubscriptionRecord, Task<bool>> confirm)
    {
        var parsed = source.StartsWith("https://", StringComparison.OrdinalIgnoreCase)
            ? await _importer.ImportUrlAsync(name, source, token)
            : await _importer.ImportTextAsync(name, existing.Source, existing.ProviderYaml, token);
        var updated = SubscriptionReconciliation.PreserveNodeIds(existing, parsed);
        token.ThrowIfCancellationRequested();
        if (ProfileRefresh.SameContents(existing, updated)) return ProfileRefreshResult.Unchanged;
        if (!await confirm(existing, updated)) return ProfileRefreshResult.Declined;
        token.ThrowIfCancellationRequested();
        await Task.Run(() => _vault.ReplaceReviewed(existing, updated), token);
        ReplaceInCollection(updated);
        return ProfileRefreshResult.Updated;
    }

    public string? UndoableSubscriptionId => _vault.UndoableId;

    public async Task<SubscriptionRecord> UndoSubscriptionAsync(SubscriptionRecord expected, CancellationToken token)
    {
        var referenced = AppRoutes.Where(route => route.Target.SubscriptionId == expected.Id && route.Target.NodeId is not null)
            .Select(route => route.Target.NodeId!).ToHashSet(StringComparer.Ordinal);
        if (NetworkOptions.ChainEntrySubscriptionId == expected.Id && NetworkOptions.ChainEntryNodeId is { } hop) referenced.Add(hop);
        var restored = await Task.Run(() => _vault.UndoReviewed(expected, referenced), token);
        ReplaceInCollection(restored);
        return restored;
    }

    public async Task AddOrReplaceRouteAsync(WindowsAppRoute route)
    {
        var processName = Path.GetFileName(route.ProcessName.Trim());
        if (string.IsNullOrWhiteSpace(processName) || processName.Contains(',') ||
            !processName.EndsWith(".exe", StringComparison.OrdinalIgnoreCase))
        {
            throw new InvalidDataException(L.T("请输入不含逗号的 Windows .exe 进程名，例如 chrome.exe"));
        }

        var normalized = new WindowsAppRoute
        {
            ProcessName = processName,
            DisplayName = string.IsNullOrWhiteSpace(route.DisplayName) ? processName : route.DisplayName.Trim(),
            Target = route.Target,
        };
        var old = AppRoutes.FirstOrDefault(item =>
            item.ProcessName.Equals(processName, StringComparison.OrdinalIgnoreCase));
        if (old is not null)
        {
            AppRoutes[AppRoutes.IndexOf(old)] = normalized;
        }
        else
        {
            AppRoutes.Add(normalized);
        }

        await SaveRoutesAsync();
    }

    public async Task<bool> RemoveRouteAsync(string processName)
    {
        var route = AppRoutes.FirstOrDefault(item =>
            item.ProcessName.Equals(processName, StringComparison.OrdinalIgnoreCase));
        if (route is null)
        {
            return false;
        }

        AppRoutes.Remove(route);
        await SaveRoutesAsync();
        return true;
    }

    // The collection changes immediately on the UI thread; the encrypted write happens on a worker, one at a time.
    // Each save carries an immutable snapshot, and a save that a newer one has overtaken is skipped.
    private async Task SaveRoutesAsync()
    {
        var snapshot = AppRoutes.ToArray();
        var version = Interlocked.Increment(ref _routeSaveVersion);
        await _routeSaveGate.WaitAsync().ConfigureAwait(false);
        try
        {
            if (version != Interlocked.Read(ref _routeSaveVersion)) return;
            await Task.Run(() => _routeStore.Save(snapshot)).ConfigureAwait(false);
        }
        finally { _routeSaveGate.Release(); }
    }

    public async Task ConnectAsync(string subscriptionId, string? nodeId, CancellationToken cancellationToken)
    {
#if WEAVE_SCENE_OWNER_PROBE
        long sceneAdmission = CaptureSceneFixtureAdmission();
#endif
        await _connectionGate.WaitAsync(cancellationToken);
        try
        {
#if WEAVE_SCENE_OWNER_PROBE
            await ConnectSceneFixtureUnderGateAsync(sceneAdmission, cancellationToken);
#else
            // The collections belong to the UI thread, which is where the gate wait resumed. Take immutable
            // snapshots now: every continuation after the first ConfigureAwait(false) runs on a worker.
            var subscriptions = Subscriptions.ToArray();
            var routes = AppRoutes.ToArray();
            var options = NetworkOptions;
            if (IsConnected) return;
            await StopCoreAsync().ConfigureAwait(false);
            _systemProxy.Recover();
            try
            {
                Status = options.EnableTun ? "正在启动 TUN" : "正在启动系统代理";
                if (options.EnableTun)
                {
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
                    broker.Exited += (_, _) =>
                    {
                        _networkScenePreview.Retire(broker);
                        if (ReferenceEquals(_broker, broker)) CoreExited();
                    };
                    var profile = BrokerProfile.FromLocal(subscriptions, routes, subscriptionId, nodeId, options);
                    BrokerRuntimeInfo runtime;
                    try { runtime = await broker.StartAsync(profile, cancellationToken).ConfigureAwait(false); }
                    catch (BrokerRequestException error)
                    { throw new IOException(error.Code switch
                        {
                            "invalid-profile" => L.T("W-S03：订阅或路由配置未通过核心服务校验。请检查节点协议及选项，更新订阅后重试。"),
                            "timeout" => L.T("W-S04：核心服务启动超时。请检查其他客户端的 TUN 状态后重试。"),
                            _ => L.T("W-S02：核心服务未能启动连接。请检查订阅、路由设置和其他客户端的 TUN 状态。"),
                        }, error); }
                    ActiveConnection = new(runtime.MixedPort, true, runtime.ProviderNodeCounts);
                }
                else
                {
                    var executable = FindMihomo() ?? throw new FileNotFoundException(L.T("未找到 mihomo.exe。请将它放到 Windows 发行包的 runtime 目录，或设置 WEAVE_MIHOMO_PATH。"));
                    _runtimeSession = RuntimeSession.Reserve(Path.Combine(_dataDirectory, "runtime-sessions"));
                    var bundle = await Task.Run(() => _configBuilder.Build(subscriptions, routes, subscriptionId, nodeId,
                        options, _runtimeSession.DirectoryPath), cancellationToken);
                    var process = new MihomoProcess(executable);
                    _process = process;
                    process.Exited += (_, _) =>
                    {
                        _networkScenePreview.Retire(process);
                        if (ReferenceEquals(_process, process)) CoreExited();
                    };
                    var validation = await process.ValidateConfigAsync(bundle, cancellationToken).ConfigureAwait(false);
                    if (!validation.IsValid) throw new InvalidDataException(L.F($"Mihomo 配置校验失败：{validation.Diagnostics}"));
                    await process.StartAsync(bundle, cancellationToken).ConfigureAwait(false);
                    ActiveConnection = new(bundle.MixedPort, false, bundle.ProviderNodeCounts);
                }
                if (!IsConnected) throw new IOException(L.T("核心在启动时退出，请检查权限及配置。"));
                var endpoint = ActiveConnection;
                // HKCU and its encrypted recovery record remain owned by the original user.
                _systemProxy.Enable(endpoint.MixedPort);
                if (!IsConnected) throw new IOException(L.T("内核在应用系统设置时退出，已取消连接"));
                Health = ConnectionHealthState.Checking;
                Status = "正在核验网络";
                StatusChanged?.Invoke(this, EventArgs.Empty);
                var checkedRevision = Interlocked.Read(ref _networkRevision);
                var checkedHealth = await ConnectionHealth.CheckAsync(endpoint, cancellationToken).ConfigureAwait(false);
                Health = checkedRevision == Interlocked.Read(ref _networkRevision) ? checkedHealth : ConnectionHealthState.Unchecked;
                if (!IsConnected) throw new IOException(L.T("核心在启动时退出，请检查权限及配置。"));
                Status = Health != ConnectionHealthState.Reachable ? "内核运行中 · 网络待确认" :
                    options.RoutingMode == RoutingMode.Direct ? "直连 · 不经过代理节点" : options.EnableTun ? "已连接 · TUN + 系统代理" : "已连接 · 系统代理";
                if (ScenePreviewBackend is { } sceneBackend)
                    _networkScenePreview.Commit(endpoint, sceneBackend, options);
                StatusChanged?.Invoke(this, EventArgs.Empty);
            }
            catch
            {
                Health = ConnectionHealthState.Unchecked;
                Status = "启动失败";
                try { _systemProxy.Recover(); }
                catch { Status = "核心已停止；系统代理恢复失败，请在 Windows 设置中检查"; }
                try { await StopCoreAsync().ConfigureAwait(false); }
                catch { Status = "核心停止尚未确认，请检查服务状态"; throw; }
                finally { StatusChanged?.Invoke(this, EventArgs.Empty); }
                throw;
            }
#endif
        }
        finally { _connectionGate.Release(); }
    }

#if WEAVE_SCENE_OWNER_PROBE
#else
    private void CoreExited()
    {
        Interlocked.Increment(ref _networkRevision);
        Health = ConnectionHealthState.Unchecked;
        Status = "核心已停止";
        try { _systemProxy.Recover(); }
        catch { Status = "核心已停止；系统代理恢复失败，请在 Windows 设置中检查"; }
        StatusChanged?.Invoke(this, EventArgs.Empty);
    }

    private async Task StopCoreAsync()
    {
        _networkScenePreview.Retire();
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

#endif
#if WEAVE_SCENE_OWNER_PROBE
    public Task DisconnectAsync() => DisconnectSceneFixtureAsync();

#else
    public async Task DisconnectAsync()
    {
        await _connectionGate.WaitAsync();
        try
        {
            _previewConnected = false;
            _networkScenePreview.Retire();
            Interlocked.Increment(ref _networkRevision);
            Exception? recoveryError = null;
            try { _systemProxy.Recover(); } catch (Exception error) { recoveryError = error; }
            Health = ConnectionHealthState.Unchecked;
            try
            {
                await StopCoreAsync().ConfigureAwait(false);
                Status = recoveryError is null ? "未连接" : "核心已停止；系统代理恢复失败，请在 Windows 设置中检查";
            }
            catch { Status = "核心停止尚未确认，请检查服务状态"; throw; }
            finally { StatusChanged?.Invoke(this, EventArgs.Empty); }
            if (recoveryError is not null) throw new IOException(L.T("内核已停止，但系统代理恢复失败；请检查 Windows 代理设置。恢复记录已保留。"), recoveryError);
        }
        finally { _connectionGate.Release(); }
    }

#endif
    public async Task<int?> ProbeNodeAsync(ConnectionEndpoint expected, string nodeName, CancellationToken token)
    {
        var broker = _broker;
        var process = _process;
        if (!ReferenceEquals(expected, ActiveConnection) || !IsConnected) throw new IOException(L.T("当前连接已失效，请重新连接"));
        if (broker is not null) return await broker.ProbeNodeAsync(nodeName, token).ConfigureAwait(false);
        var core = process ?? throw new IOException(L.T("当前连接已失效，请重新连接"));
        try { return await core.ProbeNodeAsync(nodeName, token).ConfigureAwait(false); }
        catch (ObjectDisposedException ex) { throw new IOException(L.T("当前连接已失效，请重新连接"), ex); }
    }

    public async Task<(long Down, long Up)> ReadTrafficAsync(ConnectionEndpoint expected, CancellationToken token)
    {
        var broker = _broker;
        var process = _process;
        if (!ReferenceEquals(expected, ActiveConnection) || !IsConnected) throw new IOException(L.T("当前连接已失效，请重新连接"));
        if (broker is not null) return await broker.ReadTrafficAsync(token).ConfigureAwait(false);
        var core = process ?? throw new IOException(L.T("当前连接已失效，请重新连接"));
        return await core.ReadTrafficAsync(token).ConfigureAwait(false);
    }

    public async Task<ConnectionSnapshot> ListConnectionsAsync(ConnectionEndpoint expected, CancellationToken token)
    {
        var broker = _broker;
        var process = _process;
        if (!ReferenceEquals(expected, ActiveConnection) || !IsConnected || (broker is null && process is null))
            throw new IOException(L.T("当前连接已失效，请重新连接"));
        var snapshot = broker is null ? await process!.ListConnectionsAsync(token).ConfigureAwait(false)
            : await broker.ListConnectionsAsync(token).ConfigureAwait(false);
        if (!ReferenceEquals(expected, ActiveConnection)) throw new IOException(L.T("当前连接已失效，请重新连接"));
        return snapshot;
    }

    public async Task CloseConnectionAsync(ConnectionEndpoint expected, Guid id, CancellationToken token)
    {
        await _connectionGate.WaitAsync(token).ConfigureAwait(false);
        try
        {
            if (!ReferenceEquals(expected, ActiveConnection) || !IsConnected)
                throw new IOException(L.T("当前连接已失效，请重新连接"));
            if (_broker is { } broker) await broker.CloseConnectionAsync(id, token).ConfigureAwait(false);
            else if (_process is { } process) await process.CloseConnectionAsync(id, token).ConfigureAwait(false);
            else throw new IOException(L.T("当前连接已失效，请重新连接"));
        }
        finally { _connectionGate.Release(); }
    }

    public void InvalidateNetworkEvidence()
    {
#if WEAVE_SCENE_OWNER_PROBE
        Interlocked.Increment(ref _networkRevision);
#else
        _networkScenePreview.InvalidateOlderThan(Interlocked.Increment(ref _networkRevision));
#endif
        if (!IsConnected) return;
        Health = ConnectionHealthState.Unchecked;
        Status = "网络已变化，等待重新确认";
        StatusChanged?.Invoke(this, EventArgs.Empty);
    }

#if WEAVE_SCENE_OWNER_PROBE
    public Task RecheckAsync(CancellationToken token) => Task.FromException(new NotSupportedException());

#else
    public async Task RecheckAsync(CancellationToken token)
    {
        await _connectionGate.WaitAsync(token);
        try
        {
            if (!IsConnected || ActiveConnection is not { } bundle) return;
            Health = ConnectionHealthState.Checking;
            Status = "正在核验网络";
            StatusChanged?.Invoke(this, EventArgs.Empty);
            var revision = Interlocked.Read(ref _networkRevision);
            var result = await ConnectionHealth.CheckAsync(bundle, token).ConfigureAwait(false);
            token.ThrowIfCancellationRequested();
            if (!IsConnected || !ReferenceEquals(bundle, ActiveConnection) || revision != Interlocked.Read(ref _networkRevision)) return;
            Health = result;
            Status = result == ConnectionHealthState.Reachable ? "网络连通性已确认" : "内核运行中 · 网络待确认";
            StatusChanged?.Invoke(this, EventArgs.Empty);
        }
        finally { _connectionGate.Release(); }
    }

#endif
#if WEAVE_SCENE_OWNER_PROBE
    public async ValueTask DisposeAsync()
    {
        try { await DisconnectAsync().ConfigureAwait(false); }
        finally { DisposeSceneFixture(); }
    }

#else
    public async ValueTask DisposeAsync()
    {
        await DisconnectAsync().ConfigureAwait(false);
        await _routeSaveGate.WaitAsync().ConfigureAwait(false); // let an in-flight route write finish
        _routeSaveGate.Release();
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

#endif
    private SubscriptionRecord PreserveIdentity(SubscriptionRecord record)
    {
        var old = Subscriptions.FirstOrDefault(item => item.Id == record.Id || (item.Source == record.Source &&
            (record.Source.StartsWith("https://", StringComparison.OrdinalIgnoreCase) || item.Name == record.Name)));
        if (old is null) return record;
        return SubscriptionReconciliation.PreserveNodeIds(old, record);
    }

#if WEAVE_SCENE_OWNER_PROBE
#else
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

#endif
    private void ReplaceInCollection(SubscriptionRecord record)
    {
        var old = Subscriptions.FirstOrDefault(item => item.Id == record.Id);
        if (old is not null)
        {
            var index = Subscriptions.IndexOf(old);
            Subscriptions[index] = record;
        }
        else
        {
            Subscriptions.Add(record);
        }
    }
}
