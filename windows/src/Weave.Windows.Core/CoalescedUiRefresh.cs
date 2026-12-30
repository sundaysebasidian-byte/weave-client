namespace Weave.Windows.Core;

/// <summary>One pending presentation refresh for an event source whose consumers read
/// current state. Close and publication are owned by the same UI dispatcher.
/// Request may be called from any model worker; no model lock is taken here.</summary>
internal sealed class CoalescedUiRefresh
{
    private readonly object _gate = new();
    private Func<Action, bool>? _enqueue;
    private Action? _publish;
    private object? _pending;

    internal CoalescedUiRefresh(Func<Action, bool> enqueue, Action publish) =>
        (_enqueue, _publish) = (enqueue, publish);

    internal void Request()
    {
        lock (_gate)
        {
            if (_enqueue is null || _pending is not null) return;
            AdmitLocked();
        }
    }

    private void AdmitLocked()
    {
        // Keep the captured ticket allocation out of the coalesced hot path.
        var ticket = new object();
        _pending = ticket;
        // TryEnqueue is nonblocking. Hold the short admission lock so a
        // concurrent request is not lost if this queue attempt rejects.
        try
        {
            if (_enqueue!(() => Drain(ticket))) return;
        }
        catch (InvalidOperationException) { } // dispatcher already retired
        catch (System.Runtime.InteropServices.COMException) { }
        if (ReferenceEquals(_pending, ticket)) _pending = null;
    }

    private void Drain(object ticket)
    {
        Action? publish;
        lock (_gate)
        {
            if (!ReferenceEquals(_pending, ticket)) return; // stale/duplicate callback
            _pending = null; // an event during rendering queues one trailing refresh
            publish = _publish;
        }
        // Never render with the admission lock held. MainWindow closes and
        // publishes on the same UI dispatcher, so queued callbacks cannot
        // render after Close. No retained callback owns the window afterward.
        publish?.Invoke();
    }

    internal void Close()
    {
        lock (_gate)
        {
            _pending = null;
            _enqueue = null;
            _publish = null;
        }
    }
}
