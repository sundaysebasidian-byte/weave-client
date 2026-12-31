using System.Net;
using System.Runtime.Versioning;

namespace Weave.Windows.Core;

public sealed class BrokerRequestException(string code, CoreReadinessStage readinessStage = CoreReadinessStage.Unknown)
    : IOException("The core service could not complete the request.")
{
    public string Code { get; } = code;
    public CoreReadinessStage ReadinessStage { get; } = readinessStage;
}

/// <summary>An authenticated connection owns the core lease; its control secret stays in the service.</summary>
public sealed class BrokerClient : IAsyncDisposable
{
    private sealed record Pending(TaskCompletionSource<BrokerReply> Completion, bool UsesSlot);
    private readonly Stream _stream;
    private readonly object _gate = new();
    private readonly Dictionary<long, Pending> _pending = [];
    private readonly CancellationTokenSource _lifetime = new();
    // Reserve the fourth server slot for Stop, even with three queries in flight.
    private readonly SemaphoreSlim _slots = new(3, 3);
    private readonly SemaphoreSlim _writes = new(1, 1);
    private readonly Task _reader;
    private readonly TimeSpan _responseTimeout;
    private long _sequence;
    private bool _closed;
    private int _stopping, _disposeRequested, _startAttempted;
    private Task? _stopTask;
    private BrokerRuntimeInfo? _runtime;
    private volatile bool _trafficTotals;
    private volatile bool _defaultAutomaticMember;
    private TunIpv6Readiness _tunIpv6;
    public TunIpv6Readiness TunIpv6 { get { lock (_gate) return !_closed && _runtime is not null ? _tunIpv6 : TunIpv6Readiness.Unknown; } }
    public bool IsReady { get { lock (_gate) return !_closed && _runtime is not null; } }
    public event EventHandler? Exited;

    internal BrokerClient(Stream authenticatedStream, TimeSpan? responseTimeout = null)
    {
        _responseTimeout = responseTimeout ?? TimeSpan.FromSeconds(10);
        _stream = authenticatedStream;
        _reader = ReadRepliesAsync();
    }

    [SupportedOSPlatform("windows")]
    public static async Task<BrokerClient> ConnectAsync(string installedServiceExecutable, CancellationToken token) =>
        new(await BrokerWindowsPipe.ConnectServiceAsync(installedServiceExecutable, token).ConfigureAwait(false));

    public async Task<BrokerRuntimeInfo> StartAsync(BrokerProfile profile, CancellationToken token)
    {
        if (Interlocked.Exchange(ref _startAttempted, 1) != 0) throw new InvalidOperationException("This service connection already attempted a start.");
        try
        {
            var reply = await RequestAsync(id => new BrokerStart(id, profile), token, TimeSpan.FromSeconds(60)).ConfigureAwait(false);
            if (reply.Ready != true || reply.Runtime is not { MixedPort: > 0 and <= 65535 } runtime ||
                runtime.ProviderNodeCounts is null || runtime.ProviderNodeCounts.Any(item => item.Value < 0))
                throw InvalidReply();
            var tunIpv6 = TunReadiness.ParseCapability(reply.Addresses, profile.Settings.Ipv6Enabled);
            if (tunIpv6 is null || (tunIpv6 != TunIpv6Readiness.Unknown && runtime.Ipv6Enabled != profile.Settings.Ipv6Enabled)) throw InvalidReply();
            lock (_gate)
            {
                if (_closed) throw new IOException("The core service disconnected during startup.");
                _trafficTotals = reply.Addresses?.Contains("traffic-totals-v1", StringComparer.Ordinal) == true;
                _defaultAutomaticMember = reply.Addresses?.Count(c => c == BrokerSession.DefaultAutomaticMemberCapability) == 1;
                _tunIpv6 = tunIpv6.Value;
                _runtime = runtime;
            }
            return runtime;
        }
        catch { await DisposeAsync().ConfigureAwait(false); throw; }
    }

    public async Task<bool> CheckReadyAsync(CancellationToken token)
    {
        var reply = await RequestAsync(id => new BrokerStatus(id), token).ConfigureAwait(false);
        return reply.Ready ?? throw InvalidReply();
    }

    public async Task<IPAddress[]> ResolveHostAsync(string host, CancellationToken token)
    {
        var reply = await RequestAsync(id => new BrokerResolve(id, host), token).ConfigureAwait(false);
        if (reply.Addresses is not { Length: > 0 and <= 128 } values) throw InvalidReply();
        var addresses = new List<IPAddress>();
        foreach (var value in values)
            if (IPAddress.TryParse(value, out var address)) addresses.Add(address);
            else throw InvalidReply();
        return addresses.Distinct().ToArray();
    }

    internal async Task<string?> ReadDefaultAutomaticMemberAsync(CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        // Old services never receive an unknown operation or wire field.
        if (!_defaultAutomaticMember || !IsReady) return null;
        var reply = await RequestAsync(id => new BrokerDefaultAutomaticMember(id), token, finishFrameOnCancel: true).ConfigureAwait(false);
        token.ThrowIfCancellationRequested();
        if (reply.Addresses is not { Length: <= 1 } members || reply.Runtime is not null ||
            reply.Delay is not null || reply.Down is not null || reply.Up is not null || reply.Ready is not null ||
            reply.Connections is not null || reply.TrafficTotals is not null) throw InvalidReply();
        return members.Length == 0 ? null : DefaultAutomaticExit.ValidId(members[0]) ? members[0] : throw InvalidReply();
    }

    public async Task<int?> ProbeNodeAsync(string nodeName, CancellationToken token)
    {
        // A user Stop/profile change may cancel during an already registered
        // frame. Finish that bounded frame with lease lifetime and drain its
        // reply, rather than aborting a healthy tunnel on a partial write.
        var reply = await RequestAsync(id => new BrokerProbe(id, nodeName), token, finishFrameOnCancel: true).ConfigureAwait(false);
        token.ThrowIfCancellationRequested();
        if (reply.Delay is < 1 or > 10_000) throw InvalidReply();
        return reply.Delay;
    }

    public async Task<(long Down, long Up)> ReadTrafficAsync(CancellationToken token)
    {
        var reply = await RequestAsync(id => new BrokerTraffic(id), token).ConfigureAwait(false);
        if (reply.Down is not >= 0 || reply.Up is not >= 0) throw InvalidReply();
        return (reply.Down.Value, reply.Up.Value);
    }

    public async Task<TrafficRateFrame> ReadTrafficFrameAsync(CancellationToken token)
    {
        // Negotiation is part of the existing successful Start reply; no extra
        // status or traffic request. Legacy services receive the old wire shape.
        bool include = _trafficTotals;
        var reply = await RequestAsync(id => new BrokerTraffic(id, include ? true : null), token).ConfigureAwait(false);
        if (reply.Down is not >= 0 || reply.Up is not >= 0 ||
            (!include && reply.TrafficTotals is not null) ||
            reply.TrafficTotals is { Download: < 0 } or { Upload: < 0 }) throw InvalidReply();
        return new(reply.Down.Value, reply.Up.Value, reply.TrafficTotals);
    }

    private volatile bool _connectionInspector;
    private bool _connectionTotals, _connectionApps, _connectionRowCounters;
    public async Task<ConnectionSnapshot> ListConnectionsAsync(CancellationToken token, bool includeApps = false)
    {
        if (!_connectionInspector)
        {
            var caps = await RequestAsync(id => new BrokerStatus(id), token).ConfigureAwait(false);
            if (caps.Ready != true || caps.Addresses?.Contains("connection-inspector-v1", StringComparer.Ordinal) != true)
                throw new IOException(L.T("当前服务不支持连接列表，请更新 Windows 服务"));
            _connectionTotals = caps.Addresses.Contains("engine-byte-totals-v1", StringComparer.Ordinal);
            _connectionApps = caps.Addresses.Contains("active-app-bytes-v1", StringComparer.Ordinal);
            _connectionRowCounters = caps.Addresses.Contains("connection-row-counters-v1", StringComparer.Ordinal);
            _connectionInspector = true;
        }
        var reply = await RequestAsync(id => new BrokerConnections(id, _connectionTotals ? true : null, includeApps && _connectionApps ? true : null, _connectionRowCounters ? true : null), token).ConfigureAwait(false);
        var snapshot = reply.Connections;
        if (snapshot is null || (!(includeApps && _connectionApps) && snapshot.Apps is not null) || !IsValidConnectionSnapshot(snapshot) ||
            snapshot.Rows.Any(row => row.CounterMask.HasValue != _connectionRowCounters)) throw InvalidReply();
        return snapshot;
    }

    internal static bool IsValidConnectionSnapshot(ConnectionSnapshot snapshot) =>
        snapshot is { Total: >= 0, Rows.Length: <= MihomoController.ConnectionRows } &&
        snapshot.Totals is null or { Download: >= 0, Upload: >= 0 } &&
        (snapshot.Apps is null || snapshot.Apps.IsValid(snapshot.Rows.Length)) &&
        snapshot.Rows.Length <= snapshot.Total && snapshot.Rows.All(r => r is not null && r.Id != Guid.Empty &&
            r.Host is { Length: <= 253 } && r.Network is "" or "TCP" or "UDP" && r.Rule is { Length: <= 48 } &&
            r.Download >= 0 && r.Upload >= 0 && r.CounterMaskIsValid) &&
        snapshot.Rows.Select(r => r.Id).Distinct().Count() == snapshot.Rows.Length;

    public async Task CloseConnectionAsync(Guid connectionId, CancellationToken token)
    {
        if (!_connectionInspector) throw new InvalidOperationException("Refresh the connections first.");
        var reply = await RequestAsync(id => new BrokerCloseConnection(id, connectionId), token).ConfigureAwait(false);
        if (reply.Ready != true) throw InvalidReply();
    }

    public Task StopAsync(CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        Task stop;
        lock (_gate) stop = _stopTask ??= StopCoreAsync();
        return stop.WaitAsync(token);
    }

    private async Task StopCoreAsync()
    {
        Interlocked.Exchange(ref _stopping, 1);
        try
        {
            var reply = await RequestAsync(id => new BrokerStop(id), CancellationToken.None, stopping: true).ConfigureAwait(false);
            if (reply.Ready != false) throw InvalidReply();
        }
        finally { await DisposeAsync().ConfigureAwait(false); }
    }

    private async Task<BrokerReply> RequestAsync(Func<long, BrokerRequest> create, CancellationToken token,
        TimeSpan? timeout = null, bool stopping = false, bool finishFrameOnCancel = false)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(token, _lifetime.Token);
        if (!stopping) await _slots.WaitAsync(linked.Token).ConfigureAwait(false);
        var slotOwned = !stopping;
        try
        {
            await _writes.WaitAsync(linked.Token).ConfigureAwait(false);
            Task<BrokerReply> completion;
            try
            {
                token.ThrowIfCancellationRequested();
                var id = Interlocked.Increment(ref _sequence);
                if (id <= 0) throw InvalidReply();
                var request = create(id);
                var pending = new Pending(new(TaskCreationOptions.RunContinuationsAsynchronously), !stopping);
                lock (_gate)
                {
                    if (_closed || (!stopping && Volatile.Read(ref _stopping) != 0))
                        throw new IOException("The core service connection is closing.");
                    _pending.Add(id, pending);
                    slotOwned = false; // The reader/abort path now owns this slot.
                }
                _ = pending.Completion.Task.ContinueWith(task => _ = task.Exception, CancellationToken.None,
                    TaskContinuationOptions.OnlyOnFaulted | TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
                completion = AwaitReplyAsync(pending.Completion.Task, timeout ?? _responseTimeout);
                // A cancelled caller may stop awaiting a reply that the reader must still drain.
                _ = completion.ContinueWith(task => _ = task.Exception, CancellationToken.None,
                    TaskContinuationOptions.OnlyOnFaulted | TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
                // This optional read can be retired by a page/session change. Once
                // its pending frame is registered, finish the bounded frame
                // with lease lifetime rather than cancel mid-frame and abort
                // a healthy connection. The reader still drains its reply.
                try { await BrokerWire.WriteAsync(_stream, request, finishFrameOnCancel ? _lifetime.Token : linked.Token).ConfigureAwait(false); }
                catch { Abort(); throw; } // A partial frame cannot be reused.
            }
            finally { _writes.Release(); }
            var reply = await completion.WaitAsync(token).ConfigureAwait(false);
            if (reply.Error is { } error)
            {
                if (error is not ("invalid-profile" or "timeout" or "query-failed" or "core-unavailable")) throw InvalidReply();
                throw new BrokerRequestException(error, error == "timeout" ? ReadinessEvidence.Decode(reply.Addresses) : CoreReadinessStage.Unknown);
            }
            return reply;
        }
        finally { if (slotOwned) _slots.Release(); }
    }

    // The wire request outlives a cancelled caller: keep its deadline active until
    // the reply is drained, otherwise abandoned requests can consume every slot.
    private async Task<BrokerReply> AwaitReplyAsync(Task<BrokerReply> completion, TimeSpan timeout)
    {
        try { return await completion.WaitAsync(timeout).ConfigureAwait(false); }
        catch (TimeoutException)
        {
            Abort();
            throw new IOException("The core service response timed out.");
        }
    }

    private async Task ReadRepliesAsync()
    {
        try
        {
            while (await BrokerWire.ReadAsync<BrokerReply>(_stream, _lifetime.Token).ConfigureAwait(false) is { } reply)
            {
                Pending? pending;
                lock (_gate)
                {
                    if (!_pending.Remove(reply.Id, out pending)) throw new InvalidDataException("Unsolicited service response.");
                }
                if (pending.UsesSlot) _slots.Release();
                pending.Completion.TrySetResult(reply);
            }
        }
        catch (Exception error) when (error is IOException or InvalidDataException or OperationCanceledException or ObjectDisposedException or System.Text.Json.JsonException) { }
        finally
        {
            Abort();
            if (Volatile.Read(ref _disposeRequested) == 0 && Volatile.Read(ref _stopping) == 0)
                Exited?.Invoke(this, EventArgs.Empty);
        }
    }

    private InvalidDataException InvalidReply()
    {
        Abort();
        return new("Invalid core service response.");
    }

    private void Abort()
    {
        Pending[] pending;
        lock (_gate)
        {
            if (_closed) return;
            _closed = true;
            _runtime = null;
            pending = _pending.Values.ToArray();
            _pending.Clear();
        }
        _lifetime.Cancel();
        _stream.Dispose();
        foreach (var item in pending)
        {
            if (item.UsesSlot) _slots.Release();
            item.Completion.TrySetException(new IOException("The core service disconnected."));
        }
    }

    public async ValueTask DisposeAsync()
    {
        Interlocked.Exchange(ref _disposeRequested, 1);
        Abort();
        await _reader.ConfigureAwait(false);
    }
}
