namespace Weave.Windows.Core.Tests;

public sealed class CoalescedOwnedDispatchTests
{
    private sealed record Endpoint(int Value);

    [Fact]
    public void SameOwnerBurstCoalescesWithoutConflatingEqualOrNewConnectionOwners()
    {
        var old = new Endpoint(1); var current = new Endpoint(1);
        Assert.Equal(old,current); Assert.False(ReferenceEquals(old,current));
        var queued = new System.Collections.Concurrent.ConcurrentQueue<Action>();
        var delivered = new List<Endpoint>();
        var gate=new CoalescedOwnedDispatch<Endpoint>(a=>{queued.Enqueue(a);return true;},delivered.Add);
        Parallel.For(0,5000,_=>gate.Request(old));
        Parallel.For(0,5000,_=>gate.Request(current));
        Assert.Equal(2,queued.Count);
        gate.Request(old); gate.Request(current);
        Assert.True(queued.TryDequeue(out var older));older!();
        gate.Request(old); // legitimate next event, distinct generation
        older!(); // stale duplicate cannot acquire the new ticket
        Assert.True(queued.TryDequeue(out var newer));newer!();
        Assert.True(queued.TryDequeue(out var trailing));trailing!();
        Assert.Equal(3,delivered.Count);Assert.Same(old,delivered[0]);Assert.Same(current,delivered[1]);Assert.Same(old,delivered[2]);
        Assert.Empty(queued);
    }

    [Fact]
    public void QueueRejectRetryAndCloseCannotDeliverOldOrRetainPendingOwner()
    {
        var owner=new Endpoint(1); var later=new Endpoint(2);var delivered=new List<Endpoint>();
        var callbacks=new List<Action>();int attempts=0;
        var gate=new CoalescedOwnedDispatch<Endpoint>(a=>{callbacks.Add(a);return ++attempts>1;},delivered.Add);
        gate.Request(owner);gate.Request(owner);gate.Request(later);
        Assert.Equal(3,attempts);callbacks[0]();Assert.Empty(delivered);
        callbacks[1]();Assert.Single(delivered);Assert.Same(owner,delivered[0]);
        gate.Close();gate.Close();callbacks[2]();gate.Request(later);Assert.Single(delivered);Assert.Equal(3,attempts);
    }
    [Fact]
    public void ReentrantSameOwnerAndRetiredTicketReleaseCapturedEndpoint()
    {
        var callbacks=new Queue<Action>();var owner=new Endpoint(1);int commits=0;
        CoalescedOwnedDispatch<Endpoint>? gate=null;
        gate=new(a=>{callbacks.Enqueue(a);return true;},e=>
        {
            if(++commits==1)for(int i=0;i<200;i++)gate!.Request(e);
        });
        gate.Request(owner);callbacks.Dequeue()();Assert.Single(callbacks);
        callbacks.Dequeue()();Assert.Equal(2,commits);
        var weak=QueueTemporary(gate);
        Assert.Single(callbacks);
        gate.Close(); // queued delegate still present but endpoint reference cleared
        GC.Collect();GC.WaitForPendingFinalizers();GC.Collect();
        Assert.False(weak.IsAlive);callbacks.Dequeue()();Assert.Equal(2,commits);
        GC.KeepAlive(callbacks);GC.KeepAlive(gate);GC.KeepAlive(owner);
    }

    [System.Runtime.CompilerServices.MethodImpl(System.Runtime.CompilerServices.MethodImplOptions.NoInlining)]
    private static WeakReference QueueTemporary(CoalescedOwnedDispatch<Endpoint> gate)
    {
        var temporary=new Endpoint(2);gate.Request(temporary);return new WeakReference(temporary);
    }

}
