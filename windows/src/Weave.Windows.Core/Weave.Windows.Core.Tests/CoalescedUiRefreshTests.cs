namespace Weave.Windows.Core.Tests;

public sealed class CoalescedUiRefreshTests
{
    [Fact]
    public void ConcurrentBurstPublishesLatestOnceAndReentrantWorkGetsOneTrailingFrame()
    {
        var callbacks = new System.Collections.Concurrent.ConcurrentQueue<Action>();
        int latest = 0, published = 0, commits = 0;
        CoalescedUiRefresh? gate = null;
        gate = new(a => { callbacks.Enqueue(a); return true; }, () =>
        {
            published = Volatile.Read(ref latest);
            if (Interlocked.Increment(ref commits) == 1)
            {
                Volatile.Write(ref latest, 5001);
                for (int i = 0; i < 200; i++) gate!.Request();
            }
        });
        Parallel.For(0, 5000, _ => { Interlocked.Increment(ref latest); gate.Request(); });
        Assert.Single(callbacks);
        Assert.True(callbacks.TryDequeue(out var first)); first!();
        Assert.Equal(5000, published);
        Assert.Single(callbacks);
        Assert.True(callbacks.TryDequeue(out var next));
        first!(); // stale duplicate cannot claim the newer ticket
        Assert.Equal(1, commits);
        next!();
        Assert.Equal(2, commits); Assert.Equal(5001, published); Assert.Empty(callbacks);
    }

    [Fact]
    public void RejectedOrRetiredQueueDoesNotPoisonNextRequestOrPublishAfterClose()
    {
        Action? first = null, accepted = null;
        int calls = 0, commits = 0;
        var gate = new CoalescedUiRefresh(callback =>
        {
            switch (++calls)
            {
                case 1: first = callback; return false;
                case 2: throw new InvalidOperationException();
                case 3: throw new System.Runtime.InteropServices.COMException();
                default: accepted = callback; return true;
            }
        }, () => commits++);
        gate.Request(); gate.Request(); gate.Request(); gate.Request();
        Assert.Equal(4, calls); first!(); Assert.Equal(0, commits);
        accepted!(); Assert.Equal(1, commits);
        gate.Request(); Assert.Equal(5, calls);
        gate.Close(); gate.Close(); accepted!(); gate.Request();
        Assert.Equal(1, commits); Assert.Equal(5, calls);
    }
}
