namespace Weave.Windows.Core;

/// <summary>One authenticated pipe owns one core session. Paths are supplied only by
/// the installed service host; no operation accepts a controller URL or filesystem path.</summary>
public sealed class BrokerSession(string runtimeRoot, string coreExecutable, string geoDataDirectory) : IAsyncDisposable
{
    private readonly SemaphoreSlim _lifecycle = new(1, 1);
    private RuntimeSession? _runtime;
    private MihomoProcess? _core;
    private MihomoController? _controller;
    private HashSet<string> _nodes = new(StringComparer.Ordinal);
    private bool _started;
    private bool _closed;
    internal Action<RuntimeBundle>? TestBundleObserver { get; init; }
    internal Action<string>? TestLogObserver { get; init; }
    internal Func<System.Diagnostics.Process, Task>? TestTerminateAsync { get; init; }
    internal const string DefaultAutomaticMemberCapability = "default-auto-member-v1";
    public bool CleanupPending { get; private set; }
    public bool IsReady => _core?.IsReady == true;
    public event EventHandler? Exited;

    public async Task<BrokerReply> HandleAsync(BrokerRequest request, CancellationToken token)
    {
        if (_closed) throw new ObjectDisposedException(nameof(BrokerSession));
        if (request is null || request.Id <= 0) throw new InvalidDataException("Invalid service request identifier.");
        switch (request)
        {
            case BrokerStart start:
                // Advertise in an existing v1 reply field: old decoders reject new properties.
                return new(request.Id, Runtime: await StartAsync(start.Profile, token).ConfigureAwait(false), Ready: true,
                    Addresses: ["traffic-totals-v1", TunReadiness.Capability(_core?.TunIpv6 ?? TunIpv6Readiness.Unknown), DefaultAutomaticMemberCapability]);
            case BrokerStop:
                await DisposeAsync().ConfigureAwait(false);
                return new(request.Id, Ready: false);
            case BrokerStatus:
                // v1's strict decoder rejects unknown properties, so use its existing string-list
                // slot on *status* only. Old clients read Ready; old services return no capabilities.
                return new(request.Id, Ready: IsReady, Addresses: ["connection-inspector-v1", "engine-byte-totals-v1", "active-app-bytes-v1", "connection-row-counters-v1"]);
            case BrokerConnections list:
                var snapshot = await Controller().ListConnectionsAsync(token, list.IncludeApps == true).ConfigureAwait(false);
                return new(request.Id, Connections: snapshot.ForRequest(list));
            case BrokerCloseConnection close:
                await Controller().CloseConnectionAsync(close.ConnectionId, token).ConfigureAwait(false);
                return new(request.Id, Ready: true);
            case BrokerResolve resolve:
                if (resolve.Host is not { Length: > 0 and <= 253 } || resolve.Host.Any(char.IsControl) ||
                    Uri.CheckHostName(resolve.Host) != UriHostNameType.Dns) throw new InvalidDataException("Invalid service DNS name.");
                var addresses = await Controller().ResolveHostAsync(resolve.Host, token).ConfigureAwait(false);
                return new(request.Id, Addresses: addresses.Select(address => address.ToString()).ToArray());
            case BrokerDefaultAutomaticMember:
                var memberId = await Controller().ReadDefaultAutomaticMemberAsync(token).ConfigureAwait(false);
                // Operation-scoped existing string-list field; no controller
                // output, name, credential or arbitrary data crosses the pipe.
                return new(request.Id, Addresses: memberId is null ? [] : [memberId]);
            case BrokerProbe probe:
                if (probe.NodeName is null || !_nodes.Contains(probe.NodeName)) throw new InvalidDataException("Node is not part of this session.");
                return new(request.Id, Delay: await Controller().ProbeNodeAsync(probe.NodeName, token).ConfigureAwait(false));
            case BrokerTraffic query:
                var traffic = await Controller().ReadTrafficFrameAsync(token).ConfigureAwait(false);
                return new(request.Id, Down: traffic.Down, Up: traffic.Up,
                    TrafficTotals: query.IncludeTotals == true ? traffic.Totals : null);
            default:
                throw new InvalidDataException("Unsupported service operation.");
        }
    }

    private MihomoController Controller() => IsReady && _controller is { } controller
        ? controller : throw new IOException("The owned core session is unavailable.");

    private async Task<BrokerRuntimeInfo> StartAsync(BrokerProfile profile, CancellationToken token)
    {
        await _lifecycle.WaitAsync(token).ConfigureAwait(false);
        try
        {
            if (_closed || _started) throw new InvalidOperationException("This connection already attempted to start a core.");
            if (profile is null) throw new InvalidDataException("Missing service profile.");
            _started = true;
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
            timeout.CancelAfter(TimeSpan.FromSeconds(45));
            try
            {
                _runtime = RuntimeSession.Reserve(runtimeRoot);
                var bundle = await Task.Run(() => profile.Build(_runtime.DirectoryPath, geoDataDirectory), timeout.Token).ConfigureAwait(false);
                timeout.Token.ThrowIfCancellationRequested();
                TestBundleObserver?.Invoke(bundle);
                _core = new(coreExecutable) { TestLogObserver = TestLogObserver, TestTerminateAsync = TestTerminateAsync };
                var validation = await _core.ValidateConfigAsync(bundle, timeout.Token).ConfigureAwait(false);
                if (!validation.IsValid) throw new InvalidDataException("The core rejected the service configuration.");
                await _core.StartAsync(bundle, timeout.Token).ConfigureAwait(false);
                // A failed start tears down its own child. Preserve the startup error
                // reply instead of treating that cleanup as a lost running session.
                _core.Exited += CoreExited;
                _controller = new(bundle);
                _nodes = profile.Subscriptions.SelectMany(item => item.Nodes.Select(node => MihomoConfigBuilder.NodePrefix(item.Id) + node.RawName))
                    .ToHashSet(StringComparer.Ordinal);
                if (!_core.IsReady) throw new IOException("The core exited during startup.");
                return BrokerRuntimeInfo.FromBundle(bundle, profile.Settings.Ipv6Enabled);
            }
            catch { await StopCoreAsync().ConfigureAwait(false); throw; }
        }
        finally { _lifecycle.Release(); }
    }

    private void CoreExited(object? sender, EventArgs args) => Exited?.Invoke(this, args);

    private async Task StopCoreAsync()
    {
        var core = _core;
        _controller?.Dispose();
        _controller = null;
        _nodes = new(StringComparer.Ordinal);
        try
        {
            if (core is not null)
            {
                core.Exited -= CoreExited;
                await core.DisposeAsync().ConfigureAwait(false);
                _core = null;
            }
        }
        catch
        {
            // Keep both the process handle and exclusive lease until a later stop
            // confirms exit; recovery must not remove an uncertain core's files.
            CleanupPending = true;
            throw;
        }
        var runtime = _runtime;
        if (runtime is not null)
        {
            try
            {
                CleanupPending = !await runtime.CleanupAfterCoreExitAsync().ConfigureAwait(false);
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { CleanupPending = true; }
            finally { _runtime = null; runtime.Dispose(); }
        }
    }

    public async ValueTask DisposeAsync()
    {
        await _lifecycle.WaitAsync().ConfigureAwait(false);
        try { _closed = true; await StopCoreAsync().ConfigureAwait(false); }
        finally { _lifecycle.Release(); }
    }
}
