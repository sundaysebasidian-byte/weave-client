using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Net.NetworkInformation;

namespace Weave.Windows.Core;

public sealed class MihomoProcess : IAsyncDisposable
{
    private readonly string _executablePath;
    private readonly object _gate = new();
    private readonly SemaphoreSlim _lifecycle = new(1, 1);
    private readonly HashSet<CancellationTokenSource> _operations = [];
    private Process? _process;
    private Process? _pendingValidationExit;
    private CancellationTokenSource? _logCancellation;
    private Task _logReaders = Task.CompletedTask;
    private ChildProcessLifetime? _childLifetime;
    private MihomoController? _controller;
    private CoreReadinessProbe? _readinessProbe;
    private volatile bool _ready;
    private volatile TunIpv6Readiness _tunIpv6;
    internal TunIpv6Readiness TunIpv6 => IsReady ? _tunIpv6 : TunIpv6Readiness.Unknown;
    // Only synthetic integration fixtures consume raw lines; the app receives redacted diagnostics.
    internal Action<string>? TestLogObserver { get; init; }
    internal Func<Process, Task>? TestTerminateAsync { get; init; }
    public bool IsReady => _ready && IsRunning;

    public MihomoProcess(string executablePath)
    {
        _executablePath = executablePath;
    }

    public bool IsRunning
    {
        get
        {
            lock (_gate)
            {
                return _process is { HasExited: false };
            }
        }
    }

    public string LastDiagnostics { get; private set; } = string.Empty;

    public event EventHandler? Exited;

    public Task<IPAddress[]> ResolveHostAsync(string host, CancellationToken token)
    {
        lock (_gate)
        {
            if (!_ready || _process is not { HasExited: false } || _controller is null)
                throw new HttpRequestException(L.T("本会话核心已停止，无法完成订阅 DNS 查询"));
            return _controller.ResolveHostAsync(host, token);
        }
    }

    private MihomoController ReadyController()
    {
        lock (_gate)
        {
            if (!_ready || _process is not { HasExited: false } || _controller is null)
                throw new IOException(L.T("当前连接已失效，请重新连接"));
            return _controller;
        }
    }

    internal Task<string?> ReadDefaultAutomaticMemberAsync(CancellationToken token) =>
        ReadyController().ReadDefaultAutomaticMemberAsync(token);

    public Task<int?> ProbeNodeAsync(string name, CancellationToken token) =>
        ReadyController().ProbeNodeAsync(name, token);

    public Task<(long Down, long Up)> ReadTrafficAsync(CancellationToken token) =>
        ReadyController().ReadTrafficAsync(token);

    public Task<TrafficRateFrame> ReadTrafficFrameAsync(CancellationToken token) =>
        ReadyController().ReadTrafficFrameAsync(token);

    public Task<ConnectionSnapshot> ListConnectionsAsync(CancellationToken token, bool includeApps = false) => ReadyController().ListConnectionsAsync(token, includeApps);
    public Task CloseConnectionAsync(Guid id, CancellationToken token) => ReadyController().CloseConnectionAsync(id, token);

    public Task StartAsync(RuntimeBundle bundle, CancellationToken cancellationToken = default) =>
        RunOperationAsync(async token => { await StartCoreAsync(bundle, token).ConfigureAwait(false); return true; }, cancellationToken);

    private async Task<T> RunOperationAsync<T>(Func<CancellationToken, Task<T>> operation, CancellationToken token)
    {
        CancellationTokenSource cancellation;
        lock (_gate)
        {
            cancellation = CancellationTokenSource.CreateLinkedTokenSource(token);
            _operations.Add(cancellation);
        }
        try
        {
            await _lifecycle.WaitAsync(cancellation.Token).ConfigureAwait(false);
            try { return await Task.Run(() => operation(cancellation.Token), cancellation.Token).ConfigureAwait(false); }
            finally { _lifecycle.Release(); }
        }
        finally
        {
            lock (_gate)
            {
                _operations.Remove(cancellation);
                cancellation.Dispose();
            }
        }
    }

    private async Task StartCoreAsync(RuntimeBundle bundle, CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        lock (_gate)
        {
            if (_pendingValidationExit is not null) throw new IOException("The previous configuration check has not stopped.");
            if (_process is not null)
            {
                throw new InvalidOperationException(L.T("Mihomo 已经在运行"));
            }
            _ready = false;
            _tunIpv6 = TunIpv6Readiness.Unknown;
            LastDiagnostics = string.Empty;
        }

        if (!File.Exists(_executablePath))
        {
            throw new FileNotFoundException(L.T("未找到 Mihomo Windows 核心"), _executablePath);
        }

        var startInfo = new ProcessStartInfo
        {
            FileName = _executablePath,
            Arguments = $"-d {Quote(bundle.Directory)} -f {Quote(bundle.ConfigPath)}",
            WorkingDirectory = bundle.Directory,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        // The core collects at half its default headroom: a smaller heap for a little more CPU under load.
        startInfo.Environment["GOGC"] = "50";
        var process = new Process { StartInfo = startInfo, EnableRaisingEvents = true };
        process.Exited += (_, _) =>
        {
            _ready = false;
            // Retain the exited handle until StopAsync disposes it and its log readers.
            Exited?.Invoke(this, EventArgs.Empty);
        };
        try
        {
            LocalMixedPort.EnsureAvailable(bundle.MixedPort);
            if (!process.Start()) throw new InvalidOperationException(L.T("无法启动 Mihomo"));
        }
        catch { process.Dispose(); throw; }

        CancellationTokenSource logCancellation;
        lock (_gate)
        {
            _process = process;
            _logCancellation = new CancellationTokenSource();
            logCancellation = _logCancellation;
        }
        _logReaders = Task.WhenAll(DrainAsync(process.StandardOutput, logCancellation.Token),
            DrainAsync(process.StandardError, logCancellation.Token));

        try
        {
            if (OperatingSystem.IsWindows()) _childLifetime = new ChildProcessLifetime(process);
            _controller = new MihomoController(bundle);
            _readinessProbe = new(bundle.ReadinessTargetPort);
            _tunIpv6 = await WaitForReadyAsync(bundle, process, cancellationToken).ConfigureAwait(false);
            if (process.HasExited) throw new InvalidOperationException(L.T("内核已退出"));
            _ready = true;
        }
        catch
        {
            await StopCoreAsync().ConfigureAwait(false);
            throw;
        }
    }

    public Task<(bool IsValid, string Diagnostics)> ValidateConfigAsync(
        RuntimeBundle bundle,
        CancellationToken cancellationToken = default) =>
        RunOperationAsync(token => ValidateCoreAsync(bundle, token), cancellationToken);

    private async Task<(bool IsValid, string Diagnostics)> ValidateCoreAsync(
        RuntimeBundle bundle, CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        lock (_gate)
            if (_pendingValidationExit is not null) throw new IOException("The previous configuration check has not stopped.");
        var startInfo = new ProcessStartInfo
        {
            FileName = _executablePath,
            Arguments = $"-t -d {Quote(bundle.Directory)} -f {Quote(bundle.ConfigPath)}",
            WorkingDirectory = bundle.Directory,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        var process = new Process { StartInfo = startInfo };
        var started = false;
        try
        {
            started = process.Start();
            if (!started) return (false, L.T("无法启动 Mihomo 配置检查"));
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            timeout.CancelAfter(TimeSpan.FromSeconds(10));
            // Drain both pipes before waiting; a full diagnostic pipe otherwise deadlocks validation.
            var stdout = process.StandardOutput.ReadToEndAsync(timeout.Token);
            var stderr = process.StandardError.ReadToEndAsync(timeout.Token);
            try
            {
                await process.WaitForExitAsync(timeout.Token).ConfigureAwait(false);
            }
            catch (OperationCanceledException)
            {
                await TerminateOwnedAsync(process).ConfigureAwait(false);
                try { await Task.WhenAll(stdout, stderr).ConfigureAwait(false); }
                catch (OperationCanceledException) { }
                cancellationToken.ThrowIfCancellationRequested();
                return (false, L.T("Mihomo 配置检查超时"));
            }

            var output = (await stdout.ConfigureAwait(false) + await stderr.ConfigureAwait(false)).Trim();
            return (process.ExitCode == 0, process.ExitCode == 0 ? L.T("配置校验通过") : SafeDiagnostic(output));
        }
        finally
        {
            if (!started || process.HasExited) process.Dispose();
            else lock (_gate) _pendingValidationExit = process;
        }
    }

    public async Task StopAsync(CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        Task[] cancellations;
        // Cancel queued operations as well as the active one before waiting for ownership.
        // CancelAsync schedules callbacks outside _gate; disposal uses the same lock.
        lock (_gate) cancellations = _operations.Select(operation => operation.CancelAsync()).ToArray();
        await Task.WhenAll(cancellations).WaitAsync(cancellationToken).ConfigureAwait(false);
        await _lifecycle.WaitAsync(cancellationToken).ConfigureAwait(false);
        try { await Task.Run(StopCoreAsync).ConfigureAwait(false); }
        finally { _lifecycle.Release(); }
    }

    private async Task StopCoreAsync()
    {
        _ready = false;
        Process? validation;
        lock (_gate) validation = _pendingValidationExit;
        if (validation is not null)
        {
            // Keep the handle and fail cleanup if termination cannot be confirmed.
            await TerminateOwnedAsync(validation).ConfigureAwait(false);
            lock (_gate) if (ReferenceEquals(_pendingValidationExit, validation)) _pendingValidationExit = null;
            validation.Dispose();
        }
        Process? process;
        CancellationTokenSource? cancellation;
        lock (_gate)
        {
            process = _process;
            cancellation = _logCancellation;
        }
        if (process is null) return;

        if (!process.HasExited && _controller is not null)
        {
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(2));
            try { await _controller.DisableTunAsync(timeout.Token).ConfigureAwait(false); }
            catch (Exception error) when (error is HttpRequestException or OperationCanceledException) { }
        }
        // A failed kill or wait must retain ownership. A retry must never treat an
        // uncertain live core as already stopped and release its session files.
        await TerminateOwnedAsync(process).ConfigureAwait(false);
        cancellation?.Cancel();
        await _logReaders.ConfigureAwait(false);
        _controller?.Dispose();
        _controller = null;
        _childLifetime?.Dispose();
        _childLifetime = null;
        if (_readinessProbe is { } probe)
        {
            await probe.DisposeAsync().ConfigureAwait(false);
            _readinessProbe = null;
        }
        lock (_gate)
        {
            _process = null;
            _logCancellation = null;
            process.Dispose();
            cancellation?.Dispose();
        }
    }

    public async ValueTask DisposeAsync() => await StopAsync().ConfigureAwait(false);

    private Task TerminateOwnedAsync(Process process) =>
        TestTerminateAsync is { } terminate ? terminate(process) : TerminateAndWaitAsync(process);

    private static async Task TerminateAndWaitAsync(Process process)
    {
        if (!process.HasExited)
        {
            try { process.Kill(entireProcessTree: true); }
            catch (InvalidOperationException) when (process.HasExited) { }
        }
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(5));
        await process.WaitForExitAsync(timeout.Token).ConfigureAwait(false);
    }

    private async Task<TunIpv6Readiness> WaitForReadyAsync(RuntimeBundle bundle, Process process, CancellationToken cancellationToken)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(20));
        var stage = "controller";
        try
        {
            while (true)
            {
                timeout.Token.ThrowIfCancellationRequested();
                if (process.HasExited)
                    throw new InvalidOperationException(L.F($"Mihomo 启动失败：{LastDiagnostics}"));

                try
                {
                    // Preserve the old adapter-before-controller ordering. No requests
                    // are made while the named adapter is unavailable.
                    stage = "TUN adapter";
                    if (!bundle.RequiresTun || (OperatingSystem.IsWindows() && TunReadiness.NamedAdapterUp(bundle)))
                    {
                        stage = "controller / TUN configuration";
                        var effective = await _controller!.ReadEffectiveConfigurationAsync(bundle, timeout.Token).ConfigureAwait(false);
                        if (effective is not null)
                        {
                            TunAdapterIdentity? before = null;
                            if (bundle.RequiresTun)
                            {
                                stage = OperatingSystem.IsWindows()
                                    ? TunReadiness.CheckAdapter(bundle, effective.Value, out before)
                                    : "TUN adapter unavailable";
                            }
                            if (!bundle.RequiresTun || stage.Length == 0)
                            {
                                stage = "forwarding tunnel";
                                if (await _readinessProbe!.IsForwardingAsync(bundle.ReadinessListenPort, timeout.Token).ConfigureAwait(false))
                                {
                                    stage = "mixed proxy";
                                    if (await CoreReadinessProbe.IsMixedProxyListeningAsync(bundle.MixedPort, timeout.Token).ConfigureAwait(false))
                                    {
                                        // Re-observe after the awaited probes; a disappearing adapter must not
                                        // be certified from an earlier snapshot.
                                        if (!bundle.RequiresTun)
                                        {
                                            timeout.Token.ThrowIfCancellationRequested();
                                            return TunReadiness.ConfirmedStartupState(effective.Value);
                                        }
                                        if (OperatingSystem.IsWindows())
                                        {
                                            stage = TunReadiness.CheckAdapter(bundle, effective.Value, out var after);
                                            if (stage.Length == 0 && TunReadiness.SameIdentity(before, after))
                                            {
                                                timeout.Token.ThrowIfCancellationRequested();
                                                return TunReadiness.ConfirmedStartupState(effective.Value);
                                            }
                                            if (stage.Length == 0) stage = "TUN adapter changed";
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                catch (Exception error) when (error is HttpRequestException or System.Text.Json.JsonException or OperationCanceledException or NetworkInformationException)
                { timeout.Token.ThrowIfCancellationRequested(); }
                await Task.Delay(250, timeout.Token).ConfigureAwait(false);
            }
        }
        catch (OperationCanceledException error) when (!cancellationToken.IsCancellationRequested && timeout.IsCancellationRequested)
        {
            TestLogObserver?.Invoke($"Readiness deadline: last unmet stage: {stage}.");
            throw new CoreReadinessTimeoutException(ReadinessEvidence.FromObservation(stage), error);
        }
    }

    private async Task DrainAsync(StreamReader reader, CancellationToken cancellationToken)
    {
        try
        {
            while (!cancellationToken.IsCancellationRequested)
            {
                var line = await reader.ReadLineAsync(cancellationToken).ConfigureAwait(false);
                if (line is null)
                {
                    return;
                }

                LastDiagnostics = SafeDiagnostic(line);
                TestLogObserver?.Invoke(line);
            }
        }
        catch (OperationCanceledException)
        {
            // Shutdown is expected to cancel log readers.
        }
        catch (IOException) { }
        catch (ObjectDisposedException) { }
    }

    private static string Quote(string path) => $"\"{path.Replace("\"", "\\\"", StringComparison.Ordinal)}\"";

    private static string SafeDiagnostic(string message)
    {
        if (message.Contains("address already in use", StringComparison.OrdinalIgnoreCase)) return L.T("本地端口被占用");
        if (message.Contains("permission", StringComparison.OrdinalIgnoreCase) || message.Contains("access is denied", StringComparison.OrdinalIgnoreCase)) return L.T("系统拒绝权限，请检查管理员权限");
        if (message.Contains("tun", StringComparison.OrdinalIgnoreCase)) return L.T("TUN 适配器或路由未就绪");
        return L.T("内核配置或运行错误，请检查订阅与网络设置（原始日志不展示，以避免泄露凭据）");
    }
}
