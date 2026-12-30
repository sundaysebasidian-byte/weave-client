using System.Diagnostics;

namespace Weave.Windows.Core.Tests;

public sealed class WindowsInstallActivityTests
{
    [Fact]
    public void ExistingMachineLockIsObservedWithoutOwningOrKeepingItAlive()
    {
        if (!OperatingSystem.IsWindows()) return;
        var name = @"Local\WeaveMaintenanceTest-" + Guid.NewGuid().ToString("N");
        Assert.Equal(MachineMaintenanceState.Idle, WindowsInstallActivity.ReadMaintenance(name));
        using (var held = new Mutex(false, name, out var created))
        {
            Assert.True(created);
            Assert.Equal(MachineMaintenanceState.Active, WindowsInstallActivity.ReadMaintenance(name));
            Assert.Equal(MachineMaintenanceState.Active, WindowsInstallActivity.ReadMaintenance(name));
        }
        Assert.Equal(MachineMaintenanceState.Idle, WindowsInstallActivity.ReadMaintenance(name));
    }

    [Fact]
    public async Task RealOwnedProcessRecoversAfterUnconfirmedObservationWithoutTerminating()
    {
        if (!OperatingSystem.IsWindows()) return;
        var name = @"Local\WeaveOwnedInstallerTest-" + Guid.NewGuid().ToString("N");
        using var release = new EventWaitHandle(false, EventResetMode.ManualReset, name);
        var program = Path.Combine(Environment.SystemDirectory, @"WindowsPowerShell\v1.0\powershell.exe");
        var info = new ProcessStartInfo(program) { UseShellExecute = false, CreateNoWindow = true };
        foreach (var arg in new[] { "-NoProfile", "-NonInteractive", "-Command",
            "$h=[Threading.EventWaitHandle]::OpenExisting('" + name + "');try{if(!$h.WaitOne(30000)){exit 7}}finally{$h.Dispose()};exit 0" })
            info.ArgumentList.Add(arg);
        var owned = new UpdateInstallerHandoff<Process>();
        var process = Process.Start(info) ?? throw new InvalidOperationException("Owned process did not launch");
        owned.Launch(() => process);
        var pid = process.Id;
        try
        {
            Assert.Equal(InstallerProcessState.Running, WindowsInstallActivity.ReadProcess(process));
            using var cancel = new CancellationTokenSource();
            var waiting = WindowsInstallActivity.WaitForExitAsync(process, cancel.Token);
            cancel.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => waiting.WaitAsync(TimeSpan.FromSeconds(10)));
            Assert.Equal(InstallerProcessState.Running, WindowsInstallActivity.ReadProcess(process));
            // Exercise the real state transition after a controlled failed
            // observer, with a genuine, independently signaled kernel handle.
            await Assert.ThrowsAsync<IOException>(() => owned.ObserveExitAsync(
                (_, _) => Task.FromException(new IOException("Controlled observation error")), _ => 0, CancellationToken.None));
            Assert.True(owned.RequiresReopen);
            Assert.False(owned.MayRemoveStage);
            Assert.Equal(InstallerProcessState.Running, owned.RecheckExit(WindowsInstallActivity.ReadProcess));
            release.Set();
            using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
            await WindowsInstallActivity.WaitForExitAsync(process, deadline.Token);
            Assert.Equal(pid, process.Id);
            Assert.Equal(0, process.ExitCode);
            Assert.Equal(InstallerProcessState.Exited, owned.RecheckExit(WindowsInstallActivity.ReadProcess));
            Assert.False(owned.RequiresReopen);
            Assert.True(owned.MayRemoveStage);
        }
        finally
        {
            release.Set();
            // The process is this test's exact child, never any installer or
            // other user's process. Normally the gate makes it exit itself.
            if (!process.WaitForExit(20000)) { process.Kill(); process.WaitForExit(10000); }
            owned.ReleaseHandle();
        }
    }
}
