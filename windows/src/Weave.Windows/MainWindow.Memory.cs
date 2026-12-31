using System.Runtime.InteropServices;

namespace Weave.Windows;

/// <summary>
/// A window nobody can see gives its memory back to Windows: the heap is compacted and the working set handed over, as Windows
/// itself does for a minimised app. The pages come back as they are touched when the window is shown again.
/// </summary>
public sealed partial class MainWindow
{
    private Microsoft.UI.Dispatching.DispatcherQueueTimer? _memoryRelease;
    private bool _releasingWhenHidden;

    private void TrackHiddenMemory()
    {
        var hidden = !_closed && (_hiddenToTray || _minimized);
        if (hidden == _releasingWhenHidden) return;
        _releasingWhenHidden = hidden;
        if (!hidden) { _memoryRelease?.Stop(); return; }
        if (_memoryRelease is null)
        {
            _memoryRelease = DispatcherQueue.CreateTimer();
            _memoryRelease.IsRepeating = false;
            // Long enough for a window that was only hidden for a moment to keep its pages.
            _memoryRelease.Interval = TimeSpan.FromSeconds(5);
            _memoryRelease.Tick += (_, _) =>
            {
                // Off the UI thread: finalizers of interface objects may need it.
                if (_releasingWhenHidden) _ = Task.Run(ReleaseMemory);
            };
        }
        _memoryRelease.Stop();
        _memoryRelease.Start();
    }

    private static void ReleaseMemory()
    {
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Aggressive, blocking: true, compacting: true);
        K32EmptyWorkingSet(GetCurrentProcess());
    }

    [DllImport("kernel32.dll")]
    private static extern IntPtr GetCurrentProcess();

    [DllImport("kernel32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool K32EmptyWorkingSet(IntPtr process);
}
