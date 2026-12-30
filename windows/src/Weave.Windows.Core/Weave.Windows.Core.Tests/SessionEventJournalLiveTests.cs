using Xunit;

namespace Weave.Windows.Core.Tests;

public sealed class SessionEventJournalLiveTests
{
    [Fact]
    public void OnlyAdmittedDistinctTransitionsAndNonemptyClearNotify()
    {
        var journal = new SessionEventJournal();
        int calls = 0;
        journal.Changed += (_, _) => calls++;
        journal.Record("private.example/?token=not-a-state");
        journal.Clear();
        Assert.Equal(0,calls);
        journal.Record("正在核验网络");
        journal.Record("正在核验网络");
        Assert.Equal(1,calls);
        journal.Record("内核运行中 · 网络待确认");
        Assert.Equal(2,calls);
        journal.Clear();
        journal.Clear();
        Assert.Equal(3,calls);
        Assert.Empty(journal.Latest());
        journal.Record("内核运行中 · 网络待确认");
        Assert.Equal(4,calls);
        Assert.Single(journal.Latest());
    }

    [Fact]
    public void ObserversReadCurrentSnapshotAndCanReenterWithoutDeadlock()
    {
        var journal = new SessionEventJournal();
        var snapshots = new List<int>();
        bool reentered = false;
        journal.Changed += (_, _) =>
        {
            snapshots.Add(journal.Latest().Count);
            if (!reentered)
            {
                reentered = true;
                journal.Record("网络连通性已确认");
            }
        };
        journal.Record("正在核验网络");
        Assert.Equal(new[]{1,2},snapshots);
        Assert.Equal("网络连通性已确认",journal.Latest()[0].MessageKey);
    }

    [Fact]
    public void NotificationOccursOutsideJournalLock()
    {
        var journal = new SessionEventJournal();
        bool readBeforeNotifyReturned = false;
        journal.Changed += (_, _) =>
        {
            var read = Task.Run(() => journal.Latest());
            readBeforeNotifyReturned = read.Wait(TimeSpan.FromSeconds(2)) && read.Result.Count == 1;
        };
        journal.Record("未连接");
        Assert.True(readBeforeNotifyReturned);
    }

    [Fact]
    public void FaultingObserverDoesNotLoseRecordedStateOrFollowingObserver()
    {
        var journal = new SessionEventJournal();
        int good = 0;
        EventHandler bad = (_, _) => throw new InvalidOperationException("observer");
        EventHandler next = (_, _) => good++;
        journal.Changed += bad;
        journal.Changed += next;
        journal.Record("启动失败");
        Assert.Equal(1,good);
        Assert.Equal("启动失败",Assert.Single(journal.Latest()).MessageKey);
        journal.Changed -= bad;
        journal.Changed -= next;
        journal.Record("未连接");
        Assert.Equal(1,good);
        Assert.Equal("未连接",journal.Latest()[0].MessageKey);
    }

    [Fact]
    public async Task ConcurrentTransitionsKeepPrivacyAndBoundedSnapshot()
    {
        var journal = new SessionEventJournal();
        int observed = 0;
        journal.Changed += (_, _) => Interlocked.Increment(ref observed);
        await Task.WhenAll(Enumerable.Range(0,4).Select(worker => Task.Run(() =>
        {
            for(int i=0;i<200;i++)
            {
                journal.Record(i%2==0?"正在核验网络":"未连接");
                journal.Record("synthetic-private.example");
            }
        })));
        var rows = journal.Latest();
        Assert.Equal(64,rows.Count);
        Assert.InRange(observed,64,800);
        Assert.All(rows,row=>Assert.Contains(row.MessageKey,new[]{"正在核验网络","未连接"}));
    }
}
