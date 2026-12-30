namespace Weave.Windows.Core.Tests;

public sealed class ConnectionCloseDispatchTests
{
    private static ConnectionEndpoint Endpoint() => new(43123, false, new Dictionary<string,int>());

    [Fact]
    public async Task QueuedSameEndpointNewRevisionNeverDispatchesOldClose()
    {
        using var gate = new SemaphoreSlim(1);
        await gate.WaitAsync();
        var expected = Endpoint();
        long revision = 7;
        int sent = 0;
        var task = ConnectionCloseDispatch.TryDispatchAsync(gate,new(expected,revision),()=>revision,()=>expected,()=>true,
            _=>{ sent++;return Task.CompletedTask; },CancellationToken.None);
        Assert.False(task.IsCompleted);
        revision++;
        gate.Release();
        Assert.False(await task);
        Assert.Equal(0,sent);
        Assert.Equal(1,gate.CurrentCount);
    }

    [Fact]
    public async Task QueuedSameExactCurrentOwnerPerformsOneActualDispatch()
    {
        using var gate = new SemaphoreSlim(1);
        await gate.WaitAsync();
        var expected = Endpoint();
        int sent = 0;
        using var cts = new CancellationTokenSource();
        var task = ConnectionCloseDispatch.TryDispatchAsync(gate,new(expected,7),()=>7,()=>expected,()=>true,
            ct=>{ Assert.Equal(cts.Token,ct);sent++;return Task.CompletedTask; },cts.Token);
        Assert.False(task.IsCompleted);
        gate.Release();
        Assert.True(await task);
        Assert.Equal(1,sent);
        Assert.Equal(1,gate.CurrentCount);
    }

    [Theory]
    [InlineData("same value new owner")]
    [InlineData("disconnected")]
    [InlineData("missing")]
    [InlineData("stale before queue")]
    [InlineData("revision moves during owner reads")]
    public async Task NoncurrentOwnerNeverDispatches(string reason)
    {
        using var gate = new SemaphoreSlim(1);
        var expected = Endpoint();
        ConnectionEndpoint? current = reason switch { "same value new owner"=>expected with{}, "missing"=>null,_=>expected };
        long revision = reason=="stale before queue"?8:7;
        int sent=0;
        bool Connected()
        {
            if(reason=="revision moves during owner reads") revision++;
            return reason!="disconnected";
        }
        Assert.False(await ConnectionCloseDispatch.TryDispatchAsync(gate,new(expected,7),()=>revision,()=>current,Connected,
            _=>{sent++;return Task.CompletedTask;},CancellationToken.None));
        Assert.Equal(0,sent);
        Assert.Equal(1,gate.CurrentCount);
    }

    [Fact]
    public async Task CancellationWhileWaitingDoesNotReleaseUnownedSemaphoreOrSend()
    {
        using var gate = new SemaphoreSlim(1);
        await gate.WaitAsync();
        using var cts = new CancellationTokenSource();
        var e=Endpoint();int sent=0;
        var task=ConnectionCloseDispatch.TryDispatchAsync(gate,new(e,7),()=>7,()=>e,()=>true,
            _=>{sent++;return Task.CompletedTask;},cts.Token);
        cts.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>task);
        Assert.Equal(0,sent);Assert.Equal(0,gate.CurrentCount);
        gate.Release();Assert.Equal(1,gate.CurrentCount);
    }

    [Fact]
    public async Task CancellationDuringOwnerReadsStopsBeforeTransport()
    {
        using var gate = new SemaphoreSlim(1);
        using var cts=new CancellationTokenSource();var e=Endpoint();int sent=0;
        bool Connected(){cts.Cancel();return true;}
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>ConnectionCloseDispatch.TryDispatchAsync(gate,new(e,7),()=>7,()=>e,Connected,
            _=>{sent++;return Task.CompletedTask;},cts.Token));
        Assert.Equal(0,sent);Assert.Equal(1,gate.CurrentCount);
    }

    [Fact]
    public async Task TransportErrorPropagatesAndGateIsReusable()
    {
        using var gate = new SemaphoreSlim(1);
        var e=Endpoint();int sent=0;
        await Assert.ThrowsAsync<IOException>(()=>ConnectionCloseDispatch.TryDispatchAsync(gate,new(e,7),()=>7,()=>e,()=>true,
            _=>{sent++;throw new IOException("controlled transport");},CancellationToken.None));
        Assert.Equal(1,sent);Assert.Equal(1,gate.CurrentCount);
        Assert.True(await ConnectionCloseDispatch.TryDispatchAsync(gate,new(e,7),()=>7,()=>e,()=>true,
            _=>{sent++;return Task.CompletedTask;},CancellationToken.None));
        Assert.Equal(2,sent);Assert.Equal(1,gate.CurrentCount);
    }
}
