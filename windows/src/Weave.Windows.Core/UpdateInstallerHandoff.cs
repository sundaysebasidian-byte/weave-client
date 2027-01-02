namespace Weave.Windows.Core;

// This is the exact launched-process observation, not a claim that a new
// version is running or an installer rollback completed.
internal readonly record struct UpdateInstallerExit(int? ExitCode)
{
    internal const string UnconfirmedKey = "安装程序可能仍在运行，尚未确认结束。请先处理已打开的安装程序，结束后重新打开 Weave。";
    internal const string RunningKey = "安装程序仍在运行。请完成或关闭当前安装程序，结束后可以直接重试。";
    internal const string MaintenanceKey = "另一项 Weave 安装或卸载仍在运行。请完成后重试。";
    internal const string MaintenanceUnknownKey = "暂时无法确认 Weave 安装锁的状态，请完成正在进行的安装后重试。";
    internal const string ZeroKey = "安装程序已退出。请从开始菜单重新打开 Weave，确认当前版本。";
    internal const string NonzeroKey = "安装未报告成功，可能已取消或失败。请按安装程序提示处理后重试。";
    internal bool IsWarning => ExitCode is not null and not 0;
    internal string? FeedbackKey => ExitCode switch { null => null, 0 => ZeroKey, _ => NonzeroKey };
}

// Read-only presentation. A missing owner is not proof that a prior
// installation completed; an idle lock says only what was observed now.
internal static class UpdateInstallerInspection
{
    internal const string ExitedKey = "已确认安装进程结束。请核对当前版本，再检查更新。";
    internal const string IdleKey = "当前未检测到 Weave 安装锁。若刚完成安装，请核对当前版本。";

    internal static string FeedbackKey(InstallerProcessState? owner, MachineMaintenanceState maintenance,
        string? lastExactExit = null) => owner switch
    {
        InstallerProcessState.Running => UpdateInstallerExit.RunningKey,
        InstallerProcessState.Unknown => UpdateInstallerExit.UnconfirmedKey,
        _ when maintenance == MachineMaintenanceState.Active => UpdateInstallerExit.MaintenanceKey,
        _ when maintenance != MachineMaintenanceState.Idle => UpdateInstallerExit.MaintenanceUnknownKey,
        InstallerProcessState.Exited => lastExactExit ?? ExitedKey,
        _ => lastExactExit ?? IdleKey
    };
}

// One updater-owned process handle. Never stop the installer, guess a
// replacement PID, claim descendant drain, or clean its stage while exit is
// uncertain. A later explicit check may reconcile the exact retained handle.
// The caller retains the existing verified file/directory leases during Launch.
internal sealed class UpdateInstallerHandoff<TProcess> where TProcess : class, IDisposable
{
    private TProcess? _process;
    private bool _launchAttempted, _acquired, _unidentified, _observationAttempted, _waiting, _exitObserved;

    internal bool HasAcquiredProcess => _acquired;
    internal bool ExitObserved => _exitObserved;
    internal bool MayRemoveStage => !RequiresReopen;
    internal bool RequiresReopen => (_acquired || _unidentified) && !_exitObserved;

    internal void Launch(Func<TProcess?> start)
    {
        if (_launchAttempted) throw new InvalidOperationException("Installer launch already attempted.");
        _launchAttempted = true;
        var process = start();
        if (process is null)
        {
            // Shell launch returned no identifiable process. Do not invent
            // a handle, assume installer closure, or enable another launch.
            _unidentified = true;
            throw new IOException("No identifiable installer process.");
        }
        _process = process;
        _acquired = true;
    }

    internal async Task<UpdateInstallerExit> ObserveExitAsync(Func<TProcess, CancellationToken, Task> wait,
        Func<TProcess, int> readExitCode, CancellationToken token)
    {
        if (_process is not { } process || _observationAttempted) throw new InvalidOperationException("No new installer wait.");
        _observationAttempted = true;
        _waiting = true;
        try
        {
            token.ThrowIfCancellationRequested();
            await wait(process, token).ConfigureAwait(false);
            // A successful exact process wait is independent from reading its
            // result or cancellation of the observing app after that wait.
            _exitObserved = true;
            token.ThrowIfCancellationRequested();
            int code = readExitCode(process);
            token.ThrowIfCancellationRequested();
            return new UpdateInstallerExit(code);
        }
        finally { _waiting = false; }
    }

    // Read-only while an initial asynchronous wait is in progress; the
    // UI can honor a real installer close request instead of hiding to tray.
    internal InstallerProcessState InspectProcess(Func<TProcess, InstallerProcessState> probe)
    {
        if (_exitObserved) return InstallerProcessState.Exited;
        return _process is { } process ? probe(process) : InstallerProcessState.Unknown;
    }

    internal InstallerProcessState RecheckExit(Func<TProcess, InstallerProcessState> probe)
    {
        if (_waiting) return InstallerProcessState.Unknown;
        var state = InspectProcess(probe);
        if (state == InstallerProcessState.Exited) _exitObserved = true;
        return state;
    }

    internal void ReleaseHandle()
    {
        var process = _process;
        _process = null; // handle release does not erase launch/exit evidence
        process?.Dispose();
    }
}
