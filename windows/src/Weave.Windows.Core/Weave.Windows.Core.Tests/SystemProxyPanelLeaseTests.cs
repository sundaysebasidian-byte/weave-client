namespace Weave.Windows.Core.Tests;

public sealed class SystemProxyPanelLeaseTests
{
    private static ConnectionEndpoint Endpoint(int port=32123)=>new(port,true,new Dictionary<string,int>());

    [Theory]
    [InlineData("same",true)]
    [InlineData("revision",false)]
    [InlineData("equal-endpoint",false)]
    [InlineData("other-endpoint",false)]
    [InlineData("no-endpoint",false)]
    [InlineData("disconnected",false)]
    [InlineData("invalid-port",false)]
    [InlineData("explicit-retire",false)]
    public void ExactScopeAndRetirementAreSticky(string mode,bool expected)
    {
        var e=Endpoint(mode=="invalid-port"?0:32123);
        var lease=new SystemProxyPanelLease(e,7);
        if(mode=="explicit-retire")lease.Retire();
        Assert.Equal(expected,lease.CanUse(()=>mode=="revision"?8:7,()=>mode switch
        {
            "equal-endpoint"=>e with{},"other-endpoint"=>e with{MixedPort=32124},"no-endpoint"=>null,_=>e
        },()=>mode!="disconnected"));
        Assert.Equal(!expected,lease.IsRetired);
        if(!expected)Assert.False(lease.CanUse(()=>7,()=>e,()=>true));
    }

    [Fact]
    public async Task SameEndpointNewRevisionDuringReadDiscardsActualOldEvidence()
    {
        var endpoint=Endpoint();long revision=7;
        var lease=new SystemProxyPanelLease(endpoint,revision);
        bool current()=>lease.CanUse(()=>Interlocked.Read(ref revision),()=>endpoint,()=>true);
        var held=new TaskCompletionSource<SystemProxyEvidence?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var reading=SystemProxySnapshot.ReadAsync(endpoint,current,_=>held.Task);
        Interlocked.Increment(ref revision);held.SetResult(new(ManualWebProxy.Weave,true));
        Assert.Equal(new SystemProxySnapshot(false,false,null),await reading);
        Assert.True(lease.IsRetired);
    }

    [Fact]
    public async Task StaleClickCannotCallLocalProbeAndLateResultCannotPublish()
    {
        var endpoint=Endpoint();long revision=7;
        var lease=new SystemProxyPanelLease(endpoint,revision);
        bool current()=>lease.CanUse(()=>Interlocked.Read(ref revision),()=>endpoint,()=>true);
        int calls=0;
        var held=new TaskCompletionSource<LocalProxyHandshake>(TaskCreationOptions.RunContinuationsAsynchronously);
        var testing=SystemProxySnapshot.CheckLocalPortAsync(endpoint,current,(_,_)=>{calls++;return held.Task;},default);
        Interlocked.Increment(ref revision);held.SetResult(LocalProxyHandshake.Answered);
        Assert.Equal(LocalProxyHandshake.Stale,await testing);
        Assert.Equal(LocalProxyHandshake.Stale,await SystemProxySnapshot.CheckLocalPortAsync(endpoint,current,(_,_)=>throw new Exception("retired"),default));
        Assert.Equal(1,calls);
    }

    [Theory]
    [InlineData("revision-during-endpoint")]
    [InlineData("revision-during-eligibility")]
    [InlineData("retire-during-read")]
    public void BracketAndStickyCheckRejectConcurrentChange(string phase)
    {
        var endpoint=Endpoint();long revision=7;
        var lease=new SystemProxyPanelLease(endpoint,revision);
        bool result=lease.CanUse(()=>revision,
            ()=>{if(phase=="revision-during-endpoint")revision++;return endpoint;},
            ()=>{if(phase=="revision-during-eligibility")revision++;if(phase=="retire-during-read")lease.Retire();return true;});
        Assert.False(result);Assert.True(lease.IsRetired);
    }

    [Fact]
    public async Task SameRevisionCurrentReadAndExplicitGreetingStayIndependent()
    {
        var endpoint=Endpoint();var lease=new SystemProxyPanelLease(endpoint,7);
        bool current()=>lease.CanUse(()=>7,()=>endpoint,()=>true);
        int reads=0,probes=0;
        var snapshot=await SystemProxySnapshot.ReadAsync(endpoint,current,port=>{reads++;Assert.Equal(32123,port);return Task.FromResult<SystemProxyEvidence?>(new(ManualWebProxy.HttpOnlyWeave,true));});
        Assert.Equal(new SystemProxySnapshot(true,true,new(ManualWebProxy.HttpOnlyWeave,true)),snapshot);
        Assert.Equal(1,reads);Assert.Equal(0,probes);
        Assert.Equal(LocalProxyHandshake.Answered,await SystemProxySnapshot.CheckLocalPortAsync(endpoint,current,(port,_)=>{probes++;Assert.Equal(32123,port);return Task.FromResult(LocalProxyHandshake.Answered);},default));
        Assert.Equal(1,reads);Assert.Equal(1,probes);
    }
}
