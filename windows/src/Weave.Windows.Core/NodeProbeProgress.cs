namespace Weave.Windows.Core;

// Worker completions -> one pending dispatcher callback, without a timer,
// per-node UI row rebuild or extra controller request. Close and publish are
// dispatcher-owned; Report can run on every bounded probe worker.
internal sealed class NodeProbeProgress
{
    private readonly int _total;
    private readonly Func<Action, bool> _enqueue;
    private readonly Action<int, int> _publish;
    private int _completed, _posted, _closed, _queueUnavailable;
    private int _published = -1;

    internal NodeProbeProgress(int total, Func<Action, bool> enqueue, Action<int, int> publish)
    {
        if (total <= 0) throw new ArgumentOutOfRangeException(nameof(total));
        _total = total;
        _enqueue = enqueue;
        _publish = publish;
    }

    internal int Completed => Volatile.Read(ref _completed);
    internal int Total => _total;
    private bool Closed => Volatile.Read(ref _closed) != 0;

    internal void Report()
    {
        if (Closed) return;
        int previous;
        do
        {
            previous = Completed;
            if (previous >= _total || Closed) return;
        } while (Interlocked.CompareExchange(ref _completed, previous + 1, previous) != previous);
        if (Closed || Volatile.Read(ref _queueUnavailable) != 0 || Interlocked.CompareExchange(ref _posted, 1, 0) != 0) return;
        // A worker might have observed the old queue flag before another
        // worker failed to post and released _posted. Recheck after taking it.
        if (Closed || Volatile.Read(ref _queueUnavailable) != 0)
        {
            Volatile.Write(ref _posted, 0);
            return;
        }
        try
        {
            if (!_enqueue(Drain))
            {
                // Dispatcher shutdown: keep counting real completions for the
                // terminal outcome, but don't hammer an unavailable queue.
                Volatile.Write(ref _queueUnavailable, 1);
                Volatile.Write(ref _posted, 0);
            }
        }
        catch
        {
            Volatile.Write(ref _posted, 0);
            throw;
        }
    }

    private void Drain()
    {
        // A completion concurrent with this callback can enqueue one more.
        // Read after releasing the pending flag to avoid missing a final count.
        Volatile.Write(ref _posted, 0);
        if (Closed) return;
        var value = Completed;
        if (value == _published) return;
        _published = value;
        _publish(value, _total);
    }

    // The terminal result owns the UI from now on, even if the queue already
    // contains the last worker notification.
    internal void Close() => Interlocked.Exchange(ref _closed, 1);
}
