using System.Collections.Concurrent;

namespace Weave.Windows.Core.Tests;

public sealed class NodeProbeRunTests
{
    [Fact]
    public async Task CancelledInFlightAttemptCannotReportALateCompletion()
    {
        using var cancellation=new CancellationTokenSource();
        var entered=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release=new TaskCompletionSource<int?>(TaskCreationOptions.RunContinuationsAsynchronously);
        int probes=0,reports=0;
        var run=ConnectionSampling.ProbeNodesAsync(["a","b","c"],
            (_,_)=>{Interlocked.Increment(ref probes);entered.TrySetResult();return release.Task;},
            cancellation.Token,1,(_,_)=>Interlocked.Increment(ref reports));
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        cancellation.Cancel();release.SetResult(42);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>run);
        Assert.Equal(1,probes);
        Assert.Equal(0,reports);
    }

    [Fact]
    public async Task SameEndpointChangedNetworkRevisionRejectsTheHeldOldDelay()
    {
        using var importer=new SubscriptionImporter();
        var record=importer.ImportText("fixture","inline://a","proxies: [{name: a, type: http, server: example.com, port: 80}]");
        var endpoint=new ConnectionEndpoint(32001,false,new Dictionary<string,int>{{"provider-"+record.Id,record.Nodes.Count}});
        var session=new NodeProbeSession();session.Publish(endpoint,[record]);
        long revision=7;var captured=revision;
        var held=new TaskCompletionSource<int?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var reading=session.ReadForRevisionAsync(endpoint,record,captured,()=>Interlocked.Read(ref revision),
            ()=>true,_=>held.Task,CancellationToken.None);
        Interlocked.Increment(ref revision);held.SetResult(55);
        Assert.NotEqual(captured,revision);
        await Assert.ThrowsAsync<IOException>(()=>reading);
    }

    [Fact]
    public async Task StaleRevisionAtStartOrDuringOtherOwnershipCheckCannotDispatch()
    {
        using var importer=new SubscriptionImporter();
        var record=importer.ImportText("fixture","inline://a","proxies: [{name: a, type: http, server: example.com, port: 80}]");
        var endpoint=new ConnectionEndpoint(32001,false,new Dictionary<string,int>{{"provider-"+record.Id,record.Nodes.Count}});
        var session=new NodeProbeSession();session.Publish(endpoint,[record]);
        long revision=8;
        await Assert.ThrowsAsync<IOException>(()=>session.ReadForRevisionAsync(endpoint,record,7,()=>revision,()=>true,
            _=>throw new Exception("must not dispatch stale start"),CancellationToken.None));
        await Assert.ThrowsAsync<IOException>(()=>session.ReadForRevisionAsync(endpoint,record,8,()=>revision,()=>{revision++;return true;},
            _=>throw new Exception("must not dispatch mid-check stale start"),CancellationToken.None));
        Assert.Equal(9,revision);
        Assert.Equal(55,await session.ReadForRevisionAsync(endpoint,record,9,()=>revision,()=>true,
            _=>Task.FromResult<int?>(55),CancellationToken.None));
    }

    [Fact]
    public async Task RealBatchReportsVisibleProgressBeforeItsSlowestNodeFinishes()
    {
        var queue=new ConcurrentQueue<Action>();var visible=new List<(int Done,int Total)>();
        var progress=new NodeProbeProgress(3,a=>{queue.Enqueue(a);return true;},(n,t)=>visible.Add((n,t)));
        var slow=new TaskCompletionSource<int?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var fastReports=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int fast=0;
        var run=ConnectionSampling.ProbeNodesAsync(["a","b","held"],
            (name,_)=>name=="held"?slow.Task:Task.FromResult<int?>(name=="a"?20:null),
            CancellationToken.None,3,(name,_)=>{
                progress.Report();
                if(name!="held" && Interlocked.Increment(ref fast)==2)fastReports.TrySetResult();
            });
        await fastReports.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.False(run.IsCompleted);
        Assert.Single(queue);
        Assert.True(queue.TryDequeue(out var paint));paint!();
        Assert.Equal(new[]{(2,3)},visible);
        slow.SetResult(50);
        var result=await run;
        Assert.Equal(3,result.Count);
        Assert.Equal(3,progress.Completed);
        Assert.Single(queue);
        progress.Close();
        Assert.True(queue.TryDequeue(out var late));late!();
        Assert.Equal(new[]{(2,3)},visible);
    }

    [Fact]
    public async Task ThreeLargeRoundsKeepSameRequestsAndThreeWorkersButCoalesceAllPendingProgress()
    {
        string[] names=Enumerable.Range(0,1000).Select(i=>$"node-{i}").ToArray();
        var queue=new ConcurrentQueue<Action>();int requests=0,active=0,peak=0,enqueues=0;
        var visible=new List<int>();
        var progress=new NodeProbeProgress(3000,a=>{Interlocked.Increment(ref enqueues);queue.Enqueue(a);return true;},(n,_)=>visible.Add(n));
        for(int round=0;round<3;round++)
        {
            var result=await ConnectionSampling.ProbeNodesAsync(names,async(_,_)=>{
                Interlocked.Increment(ref requests);
                int current=Interlocked.Increment(ref active);
                int old;
                do { old=Volatile.Read(ref peak);if(old>=current)break; }
                while(Interlocked.CompareExchange(ref peak,current,old)!=old);
                await Task.Yield();
                Interlocked.Decrement(ref active);
                return 42;
            },CancellationToken.None,3,(_,_)=>progress.Report());
            Assert.Equal(1000,result.Count);
        }
        Assert.Equal(3000,requests);Assert.Equal(3000,progress.Completed);
        Assert.InRange(peak,1,3);Assert.Equal(1,enqueues);
        Assert.True(queue.TryDequeue(out var next));next!();
        Assert.Equal(new[]{3000},visible);
        Assert.Empty(queue);
    }

    [Fact]
    public void CompletionWhileDispatcherIsPublishingPostsAtMostOneMoreAndNeverLosesFinalCount()
    {
        var queue=new Queue<Action>();var values=new List<int>();
        NodeProbeProgress? progress=null;
        progress=new NodeProbeProgress(5,a=>{queue.Enqueue(a);return true;},(done,_)=>{
            values.Add(done);
            if(done==2){progress!.Report();progress.Report();progress.Report();}
        });
        progress.Report();progress.Report();
        Assert.Single(queue);
        queue.Dequeue()();
        Assert.Equal(new[]{2},values);Assert.Single(queue);
        queue.Dequeue()();
        Assert.Equal(new[]{2,5},values);Assert.Empty(queue);
        progress.Report();Assert.Empty(queue);
        Assert.Equal(5,progress.Completed);
    }

    [Fact]
    public void AnUnavailableDispatcherDoesNotCausePerAttemptQueueChurnOrLoseActualCount()
    {
        int posts=0;
        var progress=new NodeProbeProgress(1000,_=>{Interlocked.Increment(ref posts);Thread.Yield();return false;},(_,_)=>Assert.Fail("queue unavailable"));
        Parallel.For(0,1000,_=>progress.Report());
        Assert.Equal(1,posts);Assert.Equal(1000,progress.Completed);
        progress.Close();progress.Report();Assert.Equal(1000,progress.Completed);
    }

    [Fact]
    public void RetiringBeforeQueuedProgressAndNewRunCannotOverwriteNewerPresentation()
    {
        var queue=new Queue<Action>();var shown="none";
        var old=new NodeProbeProgress(3,a=>{queue.Enqueue(a);return true;},(n,_)=>shown=$"old {n}");
        old.Report();old.Close();
        var next=new NodeProbeProgress(4,a=>{queue.Enqueue(a);return true;},(n,_)=>shown=$"new {n}");
        next.Report();queue.Dequeue()();Assert.Equal("none",shown);
        queue.Dequeue()();Assert.Equal("new 1",shown);
        old.Report();Assert.Empty(queue);Assert.Equal(1,old.Completed);
    }
}
