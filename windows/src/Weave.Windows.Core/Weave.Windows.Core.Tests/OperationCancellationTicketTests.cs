using Weave.Windows.Core;
using Xunit;
namespace Weave.Windows.Core.Tests;
public sealed class OperationCancellationTicketTests
{
    [Fact] public async Task RequestsImmediatelyButDoesNotBlockAndDrainsBeforeDisposal()
    {
        using var source=new CancellationTokenSource();
        using var release=new ManualResetEventSlim(false);
        var entered=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int calls=0;
        using var registration=source.Token.Register(()=>{Interlocked.Increment(ref calls);entered.TrySetResult();release.Wait(TimeSpan.FromSeconds(5));});
        var ticket=new OperationCancellationTicket(source);
        try
        {
            Assert.True(ticket.Request(source,false));Assert.True(source.IsCancellationRequested);
            await entered.Task.WaitAsync(TimeSpan.FromSeconds(3));
            var drain=ticket.DrainAsync();Assert.False(drain.IsCompleted);
            Assert.True(ticket.Request(source,false));Assert.Equal(1,Volatile.Read(ref calls));
            release.Set();Assert.True(await drain.WaitAsync(TimeSpan.FromSeconds(3)));
            Assert.Equal(1,Volatile.Read(ref calls));
        }
        finally{release.Set();await ticket.DrainAsync();}
    }
    [Fact] public async Task StaleOwnerAndWindowClosingNeverCancelNewOperation()
    {
        using var old=new CancellationTokenSource();using var current=new CancellationTokenSource();
        var a=new OperationCancellationTicket(old);var b=new OperationCancellationTicket(current);
        Assert.False(a.Request(current,false));Assert.False(b.Request(current,true));
        Assert.False(old.IsCancellationRequested);Assert.False(current.IsCancellationRequested);
        Assert.True(b.Request(current,false));Assert.False(old.IsCancellationRequested);Assert.True(current.IsCancellationRequested);
        Assert.True(await b.DrainAsync());
    }
    [Fact] public async Task AlreadyCanceledLifetimeIsNotRedispatched()
    {
        using var lifetime=new CancellationTokenSource();using var child=CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
        var ticket=new OperationCancellationTicket(child);int calls=0;
        using var registration=child.Token.Register(()=>Interlocked.Increment(ref calls));
        lifetime.Cancel();Assert.True(ticket.IsRequested);Assert.True(ticket.Request(child,false));
        Assert.True(await ticket.DrainAsync());Assert.Equal(1,calls);
    }
    [Fact] public async Task CallbackFailureDoesNotEscapeOrInventSuccess()
    {
        using var source=new CancellationTokenSource();var ticket=new OperationCancellationTicket(source);
        using var registration=source.Token.Register(()=>throw new InvalidOperationException("synthetic callback"));
        Assert.True(ticket.Request(source,false));Assert.True(ticket.IsRequested);
        Assert.False(await ticket.DrainAsync());Assert.True(ticket.Request(source,false));
        Assert.False(await ticket.DrainAsync());
    }
    [Fact] public async Task OrdinaryCompletionDoesNotCancel()
    {
        using var source=new CancellationTokenSource();var ticket=new OperationCancellationTicket(source);
        Assert.True(await ticket.DrainAsync());Assert.False(ticket.IsRequested);
        Assert.False(ticket.Request(null,false));Assert.False(source.IsCancellationRequested);
    }
}
