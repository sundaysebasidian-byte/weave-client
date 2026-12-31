using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace Weave.Windows.Core;

internal enum InstallerProcessState { Unknown, Running, Exited }
internal enum MachineMaintenanceState { Unknown, Active, Idle }

// Only the exact acquired process handle is evidence of that launch's exit.
// The setup/uninstall global existence mutex independently protects against
// starting another maintenance attempt while the machine is being changed.
internal static class WindowsInstallActivity
{
    internal const string MaintenanceMutex = @"Global\WeaveMachineSetup";

    [DllImport("kernel32.dll", SetLastError = true, ExactSpelling = true)]
    private static extern uint WaitForSingleObject(SafeProcessHandle process, uint milliseconds);

    [DllImport("kernel32.dll", SetLastError = true, ExactSpelling = true, CharSet = CharSet.Unicode)]
    private static extern SafeWaitHandle OpenMutexW(uint desiredAccess, [MarshalAs(UnmanagedType.Bool)] bool inherit, string name);

    internal static InstallerProcessState ReadProcess(Process process)
    {
        if (!OperatingSystem.IsWindows()) return InstallerProcessState.Unknown;
        try
        {
            return WaitForSingleObject(process.SafeHandle, 0) switch
            {
                0 => InstallerProcessState.Exited,
                258 => InstallerProcessState.Running,
                _ => InstallerProcessState.Unknown
            };
        }
        catch (Exception error) when (error is InvalidOperationException or System.ComponentModel.Win32Exception or UnauthorizedAccessException)
        { return InstallerProcessState.Unknown; }
    }

    private sealed class ProcessWaitHandle : WaitHandle
    {
        // The caller AddRefs the exact Process safe handle for the full wait.
        internal ProcessWaitHandle(SafeProcessHandle handle)
        { SafeWaitHandle = new SafeWaitHandle(handle.DangerousGetHandle(), ownsHandle: false); }
    }

    internal static Task WaitForExitAsync(Process process, CancellationToken token) =>
        Task.Run(() =>
        {
            token.ThrowIfCancellationRequested();
            var handle = process.SafeHandle;
            bool added = false;
            try
            {
                handle.DangerousAddRef(ref added);
                using var wait = new ProcessWaitHandle(handle);
                // Kernel-signaled exit does not require exit-code query rights,
                // and cancellation never ends the installer. No polling.
                if (WaitHandle.WaitAny(new WaitHandle[] { wait, token.WaitHandle }) != 0)
                {
                    token.ThrowIfCancellationRequested();
                    throw new IOException("Installer wait did not report an exact process exit.");
                }
            }
            finally { if (added) handle.DangerousRelease(); }
        });

    internal static MachineMaintenanceState ReadMaintenance(string name = MaintenanceMutex)
    {
        if (!OperatingSystem.IsWindows()) return MachineMaintenanceState.Unknown;
        // Open only; never own, reset or create the installer mutex.
        using var handle = OpenMutexW(0x00100000, false, name); // SYNCHRONIZE
        if (!handle.IsInvalid) return MachineMaintenanceState.Active;
        return Marshal.GetLastWin32Error() == 2 // ERROR_FILE_NOT_FOUND
            ? MachineMaintenanceState.Idle : MachineMaintenanceState.Unknown;
    }
}
