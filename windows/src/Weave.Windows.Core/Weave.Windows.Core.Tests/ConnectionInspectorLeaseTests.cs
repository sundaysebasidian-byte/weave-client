using System.Collections.Generic;
namespace Weave.Windows.Core.Tests;

public sealed class ConnectionInspectorLeaseTests
{
    private static ConnectionEndpoint New() => new(43123,false,new Dictionary<string,int>());
    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void LiveMatchingViewCanReadAndClick(bool apps)
    {
        var e=New();using var lease=new ConnectionInspectorLease(e,5,CancellationToken.None);
        Assert.True(lease.CanUse(e,5,true));
        Assert.True(lease.CanPublish(e,5,true,apps,apps));
        Assert.False(lease.CanPublish(e,5,true,apps,!apps));
        Assert.False(lease.TryRetireIfChanged(e,5,true));
        Assert.False(lease.Token.IsCancellationRequested);
    }
    [Theory]
    [InlineData(4)]
    [InlineData(6)]
    [InlineData(long.MaxValue)]
    [InlineData(long.MinValue)]
    public void SameEndpointDifferentRevisionFailsBeforeStatusDispatch(long observed)
    {
        var e=New();using var lease=new ConnectionInspectorLease(e,5,CancellationToken.None);
        // UI status enqueued but not yet run: synchronous user action and
        // awaited publication must independently reject changed revision.
        Assert.False(lease.CanUse(e,observed,true));
        Assert.False(lease.CanPublish(e,observed,true,false,false));
        Assert.False(lease.CanHandoff(e,observed,true));
    }
    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void EqualValuedReplacementEndpointRejectsOldSnapshot(bool apps)
    {
        var e=New();var next=e with{};Assert.Equal(e,next);Assert.NotSame(e,next);
        using var lease=new ConnectionInspectorLease(e,5,CancellationToken.None);
        Assert.False(lease.CanUse(next,5,true));
        Assert.False(lease.CanPublish(next,5,true,apps,apps));
        Assert.True(lease.TryRetireIfChanged(next,5,true));
        Assert.True(lease.Token.IsCancellationRequested);
    }
    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void DisconnectedOrAbsentEndpointRetiresAndCannotResurrect(bool sameReference)
    {
        var e=New();using var lease=new ConnectionInspectorLease(e,5,CancellationToken.None);
        var observed=sameReference?e:null;
        Assert.False(lease.CanUse(observed,5,false));
        Assert.False(lease.CanPublish(observed,5,false,true,true));
        Assert.True(lease.TryRetireIfChanged(observed,5,false));
        Assert.True(lease.IsRetired);
        Assert.False(lease.TryRetireIfChanged(e,5,true));
        Assert.False(lease.CanUse(e,5,true));
        Assert.False(lease.CanHandoff(e,5,true));
        Assert.True(lease.Token.IsCancellationRequested);
    }
    [Fact]
    public async Task HeldReadActuallyCanceledAndDrainedBeforeLateResponseCanPublish()
    {
        var e=New();using var lease=new ConnectionInspectorLease(e,9,CancellationToken.None);
        var release=new TaskCompletionSource<int>(TaskCreationOptions.RunContinuationsAsynchronously);
        var entered=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int published=0;
        async Task Read()
        {
            entered.SetResult();
            await release.Task.WaitAsync(lease.Token);
            if(lease.CanPublish(e,10,true,false,false))Interlocked.Increment(ref published);
        }
        var pending=Read();
        await entered.Task;
        Assert.False(pending.IsCompleted);
        try
        {
            Assert.True(lease.TryRetireIfChanged(e,10,true));
            await Assert.ThrowsAnyAsync<OperationCanceledException>(async()=>await pending.WaitAsync(TimeSpan.FromSeconds(1)));
            Assert.True(pending.IsCompleted);
        }
        finally{release.TrySetResult(42);try{await pending.WaitAsync(TimeSpan.FromSeconds(1));}catch(OperationCanceledException){}}
        Assert.Equal(0,published);
    }
    [Fact]
    public async Task NormalModalCloseDrainsReadButCurrentConfirmedHandoffCanProceed()
    {
        var e=New();using var lease=new ConnectionInspectorLease(e,9,CancellationToken.None);
        var held=new TaskCompletionSource<int>(TaskCreationOptions.RunContinuationsAsynchronously);
        var pending=held.Task.WaitAsync(lease.Token);
        Assert.False(pending.IsCompleted);
        lease.Close();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(async()=>await pending.WaitAsync(TimeSpan.FromSeconds(1)));
        Assert.True(lease.IsClosed);
        Assert.False(lease.IsRetired);
        Assert.False(lease.CanUse(e,9,true));
        Assert.False(lease.CanPublish(e,9,true,false,false));
        Assert.True(lease.CanHandoff(e,9,true));
        Assert.False(lease.CanHandoff(e,10,true));
        Assert.False(lease.CanHandoff(e,9,false));
    }
    [Fact]
    public void WindowCancellationBlocksHandoffEvenIfEndpointUnchanged()
    {
        var e=New();using var life=new CancellationTokenSource();
        using var lease=new ConnectionInspectorLease(e,5,life.Token);
        life.Cancel();
        Assert.True(lease.Token.IsCancellationRequested);
        Assert.False(lease.CanUse(e,5,true));
        Assert.False(lease.CanPublish(e,5,true,false,false));
        Assert.False(lease.CanHandoff(e,5,true));
    }
    [Fact]
    public void RetiredOrDisposedOldModalCannotAffectNewOwner()
    {
        var e=New();using var old=new ConnectionInspectorLease(e,5,CancellationToken.None);
        var next=New();using var now=new ConnectionInspectorLease(next,6,CancellationToken.None);
        Assert.True(old.TryRetireIfChanged(next,6,true));old.Close();
        Assert.False(old.TryRetireIfChanged(next,6,true));
        Assert.False(old.CanHandoff(next,6,true));
        Assert.True(now.CanUse(next,6,true));
        Assert.False(now.Token.IsCancellationRequested);
    }
    [Fact]
    public void ThrowingCancellationCallbackCannotKeepLeaseActionable()
    {
        var e=New();using var lease=new ConnectionInspectorLease(e,5,CancellationToken.None);
        using var bad=lease.Token.Register(()=>throw new InvalidOperationException("synthetic cancellation error"));
        Assert.True(lease.TryRetireIfChanged(e,6,true));
        Assert.True(lease.Token.IsCancellationRequested);
        Assert.False(lease.CanUse(e,6,true));
        Assert.False(lease.CanHandoff(e,6,true));
    }
}

public sealed class InspectorRowMutationFenceTests
{
    private static ConnectionEndpoint Endpoint() => new(43123,false,new Dictionary<string,int>());

    [Fact]
    public void ImmediateClearNegativeControlCanReinsertStaleRowsButActualFenceClearsOnUnwind()
    {
        // Countercontrol: clearing synchronously inside an already entered
        // collection callback does not stop the caller's next insertion.
        var control=new List<string>{"original"};
        void NaiveSelection(){control.Clear();}
        control.Add("first");
        NaiveSelection();
        control.Add("late stale");
        Assert.Equal(new[]{"late stale"},control);

        var e=Endpoint();using var lease=new ConnectionInspectorLease(e,3,CancellationToken.None);
        var rows=new List<string>{"original"};int clears=0,forbidden=0;
        var fence=new InspectorRowMutationFence(()=>{clears++;rows.Clear();});
        fence.Mutate(()=>
        {
            rows.Add("first");
            Assert.True(fence.IsMutating);
            Assert.True(lease.TryRetireIfChanged(e,4,true)); // inside real mutation callback shape
            fence.RequestClear();
            Assert.True(lease.Token.IsCancellationRequested);
            Assert.False(lease.CanUse(e,4,true));
            Assert.False(lease.CanPublish(e,4,true,false,false));
            Assert.Equal(0,clears);
            fence.Mutate(()=>forbidden++); // new reentrant action not admitted
            rows.Add("late stale"); // original mutator can still finish
        });
        Assert.False(fence.IsMutating);
        Assert.Empty(rows);
        Assert.Equal(1,clears);
        // Next dispatcher user event cannot revive the old owner.
        fence.Mutate(()=>{rows.Add("late reactivation");forbidden++;});
        fence.RequestClear();
        Assert.False(lease.CanUse(e,3,true));
        Assert.False(lease.CanHandoff(e,3,true));
        Assert.Empty(rows);
        Assert.Equal(0,forbidden);
        Assert.Equal(1,clears);
    }

    [Fact]
    public void NestedCallbacksCoalesceRetirementAndClearBeforeNextUserEvent()
    {
        var e=Endpoint();using var lease=new ConnectionInspectorLease(e,7,CancellationToken.None);
        var events=new List<string>();
        InspectorRowMutationFence? fence=null;
        fence=new InspectorRowMutationFence(()=>
        {
            events.Add("clear");
            fence!.Mutate(()=>events.Add("forbidden-in-clear"));
        });
        fence.Mutate(()=>
        {
            events.Add("outer-enter");
            fence.Mutate(()=>
            {
                events.Add("inner-enter");
                Assert.True(lease.TryRetireIfChanged(e,8,true));
                fence.RequestClear();fence.RequestClear();
                events.Add("retired");
                Assert.True(fence.IsMutating);
                Assert.False(lease.CanPublish(e,8,true,true,true));
            });
            events.Add("inner-left");
            Assert.DoesNotContain("clear",events);
            events.Add("outer-left");
        });
        events.Add("next-user-event");
        fence.Mutate(()=>events.Add("forbidden-after-clear"));
        Assert.Equal(new[]{"outer-enter","inner-enter","retired","inner-left","outer-left","clear","next-user-event"},events);
        Assert.True(lease.IsRetired);
    }

    [Fact]
    public void ExceptionInsideOwnedMutationStillClearsBeforePropagation()
    {
        var e=Endpoint();using var lease=new ConnectionInspectorLease(e,1,CancellationToken.None);
        var rows=new List<string>{"sensitive"};int clears=0;
        var f=new InspectorRowMutationFence(()=>{clears++;rows.Clear();});
        var error=new InvalidOperationException("actual synthetic provider exception");
        Assert.Same(error,Assert.Throws<InvalidOperationException>(()=>f.Mutate(()=>
        {
            Assert.True(lease.TryRetireIfChanged(null,2,false));
            f.RequestClear();throw error;
        })));
        Assert.Equal(1,clears);Assert.Empty(rows);Assert.False(f.IsMutating);
        Assert.False(lease.CanPublish(e,1,true,false,false));
    }

    [Fact]
    public void LiveMutationsRemainOrderedAndIdleClearCannotAffectAnotherModal()
    {
        var e=Endpoint();using var lease=new ConnectionInspectorLease(e,1,CancellationToken.None);
        var next=Endpoint();using var newLease=new ConnectionInspectorLease(next,2,CancellationToken.None);
        var a=new List<int>();var b=new List<int>();int clears=0;
        var old=new InspectorRowMutationFence(()=>{a.Clear();clears++;});
        var fresh=new InspectorRowMutationFence(b.Clear);
        old.Mutate(()=>{a.Add(1);old.Mutate(()=>a.Add(2));a.Add(3);});
        Assert.Equal(new[]{1,2,3},a);
        Assert.True(lease.CanUse(e,1,true));Assert.Equal(0,clears);
        lease.Close(); // a status callback from the closed modal cannot retire a fresh modal
        Assert.False(lease.TryRetireIfChanged(next,2,true));
        Assert.False(lease.CanUse(next,2,true));
        old.RequestClear();
        old.Mutate(()=>a.Add(99));fresh.Mutate(()=>b.Add(4));
        Assert.Empty(a);Assert.Equal(1,clears);Assert.Equal(new[]{4},b);
        Assert.True(newLease.CanUse(next,2,true));
    }
}
