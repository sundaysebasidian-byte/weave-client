using System.Diagnostics;
using System.Text.Json;
using Weave.Windows.Core;
namespace Weave.Windows;

public sealed partial class MainWindow
{
    // QA-only source, compiled in a separate runner copy. No shipping binary contains this hook.
    private void PrepareActualOwnerCloseQa(string capture)
    {
        if (Environment.GetEnvironmentVariable("GITHUB_ACTIONS") != "true" ||
            Environment.GetEnvironmentVariable("WEAVE_UI_SELF_TEST") != "1" ||
            Environment.GetEnvironmentVariable("WEAVE_OWNER_CLOSE_QA") != "1" ||
            string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT")))
            throw new InvalidOperationException("Exact disposable close QA required.");
        if (!_closeToTray || _tray?.Available != true || _hiddenToTray ||
            _activeUpdateInstaller is not null || _pendingUpdateInstaller is not null ||
            InstallerRequiresWindowExit() || WindowsInstallActivity.ReadMaintenance() != MachineMaintenanceState.Idle)
            throw new InvalidOperationException("Actual default-tray initial idle close precondition.");
        var armName = @"Local\WeaveOwnerCloseArm-" + Guid.NewGuid().ToString("N");
        var arm = new EventWaitHandle(false, EventResetMode.ManualReset, armName);
        File.WriteAllText(capture + ".owner-idle.json", JsonSerializer.Serialize(new
        { pid = Environment.ProcessId, armName, closeToTray = _closeToTray, trayAvailable = _tray.Available, activeOwner = false, requiresExit = InstallerRequiresWindowExit() }));
        _ = ArmAfterIdleClose();
        async Task ArmAfterIdleClose()
        {
            try
            {
                if (!await Task.Run(() => arm.WaitOne(TimeSpan.FromSeconds(45))))
                    throw new InvalidOperationException("Actual idle-close witness did not arm.");
                if (!_hiddenToTray || _shuttingDown || !_closeToTray)
                    throw new InvalidOperationException("Ordinary actual close did not hide to tray.");
                var exitName = @"Local\WeaveOwnerCloseChild-" + Guid.NewGuid().ToString("N");
                using var signal = new EventWaitHandle(false, EventResetMode.ManualReset, exitName);
                // Controller retains this exact event before the app closes; helper is an owned local
                // non-installing process, no package execution or system mutations.
                var args = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, @"WindowsPowerShell\v1.0\powershell.exe"))
                { UseShellExecute = false, CreateNoWindow = true };
                foreach (var arg in new[] { "-NoProfile", "-NonInteractive", "-Command",
                    "$h=[Threading.EventWaitHandle]::OpenExisting('" + exitName + "');try{if(!$h.WaitOne(45000)){exit 7}}finally{$h.Dispose()};exit 0" })
                    args.ArgumentList.Add(arg);
                var child = Process.Start(args) ?? throw new InvalidOperationException("Actual QA owner child launch.");
                var owner = new UpdateInstallerHandoff<Process>();
                owner.Launch(() => child);
                _activeUpdateInstaller = owner;
                if (!InstallerRequiresWindowExit() || child.HasExited || !_closeToTray)
                    throw new InvalidOperationException("Actual owned installer close condition.");
                var wasHidden = _hiddenToTray;
                ShowFromTray();
                File.WriteAllText(capture + ".owner-active.json", JsonSerializer.Serialize(new
                {
                    pid = Environment.ProcessId, childPid = child.Id, childBirthUtc = child.StartTime.ToUniversalTime().ToString("O"),
                    exitName, closeToTray = _closeToTray, trayAvailable = _tray?.Available == true,
                    hiddenAfterIdle = wasHidden, activeOwner = true, requiresExit = InstallerRequiresWindowExit()
                }));
                // Keep the helper's event/owned process alive until controller signals after actual close.
                try { await owner.ObserveExitAsync(WindowsInstallActivity.WaitForExitAsync, process => process.ExitCode, _lifetime.Token); }
                catch (OperationCanceledException) { }
                finally { owner.ReleaseHandle(); }
            }
            catch (Exception error)
            {
                File.WriteAllText(capture + ".owner-error.txt", error.GetType().Name + ":" + error.Message);
            }
            finally { arm.Dispose(); }
        }
    }
}
