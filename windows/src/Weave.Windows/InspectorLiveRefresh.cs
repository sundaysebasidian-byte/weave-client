namespace Weave.Windows;

// A single owned, one-shot dispatcher timer. No catch-up bursts, background
// requests, or old queued tick after disabling/re-enabling.
internal sealed class InspectorLiveRefresh(TimeProvider clock, Action start, Action stop,
    Func<bool> canArm, Func<bool> canRead, Func<Task> read)
{
    internal static readonly TimeSpan Interval = TimeSpan.FromSeconds(5);
    private long? _armedAt;
    private bool _reading, _retired;

    internal void Rearm()
    {
        if (_retired) return;
        _armedAt = null;
        stop();
        if (_reading || !canArm() || _retired) return;
        _armedAt = clock.GetTimestamp();
        start();
    }

    internal async Task TickAsync()
    {
        if (_retired || _reading || _armedAt is not long armed) return;
        if (clock.GetElapsedTime(armed) < Interval) { Rearm(); return; }
        _armedAt = null;
        if (!canArm() || _retired) return;
        _reading = true;
        try { if (canRead() && !_retired) await read(); }
        finally { _reading = false; Rearm(); }
    }

    internal void Retire()
    {
        if (_retired) return;
        _retired = true;
        _armedAt = null;
        stop();
    }
}
