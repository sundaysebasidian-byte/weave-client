namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionNodeHistoryTests
{
    private static SubscriptionRecord Import(string provider,string host,int port=8080)
    {
        using var importer=new SubscriptionImporter();
        return importer.ImportText(provider,"https://"+provider+".invalid/sub",
            $"proxies: [{{name: shared, type: http, server: {host}.invalid, port: {port}}}]");
    }
    private static ConnectionEndpoint Endpoint(params SubscriptionRecord[] profiles) =>
        new(42,false,profiles.ToDictionary(p=>"provider-"+p.Id,p=>p.Nodes.Count));
    private static string Node(SubscriptionRecord profile)=>profile.Nodes.Single().Id;

    [Fact] public void IdenticalNodeIdsHaveIndependentSamplesAndHealthAndDelete()
    {
        var a=Import("alpha","one");var b=Import("beta","two");
        Assert.NotEqual(a.Id,b.Id);Assert.Equal(Node(a),Node(b));Assert.NotEqual(a.ProviderYaml,b.ProviderYaml);
        var history=new SubscriptionNodeHistory(3);
        history.For(a).Record(Node(a),25);
        Assert.False(history.For(b).Latest(Node(b)).Tested);
        Assert.Empty(history.For(b).Samples(Node(b)));
        Assert.Null(SubscriptionHealth.Fraction(b.Nodes,history.For(b)));
        Assert.Equal(1,SubscriptionHealth.Fraction(a.Nodes,history.For(a)));
        history.For(b).Record(Node(b),null);
        Assert.Equal((true,(int?)null),history.For(b).Latest(Node(b)));
        Assert.Equal(0,SubscriptionHealth.Fraction(b.Nodes,history.For(b)));
        Assert.Equal((true,(int?)25),history.For(a).Latest(Node(a)));
        history.Forget(b);
        Assert.False(history.For(b).Latest(Node(b)).Tested);
        Assert.Equal((true,(int?)25),history.For(a).Latest(Node(a)));
    }

    [Fact] public void RefreshSameStableIdDifferentConfigStartsUnknownAndOldDeleteDoesNotEraseNew()
    {
        var old=Import("alpha","one");var fresh=Import("alpha","two",8081);
        Assert.Equal(old.Id,fresh.Id);Assert.Equal(Node(old),Node(fresh));Assert.NotEqual(old.ProviderYaml,fresh.ProviderYaml);
        var history=new SubscriptionNodeHistory(3);
        var previous=history.For(old);
        previous.Record(Node(old),25);previous.Record(Node(old),null);previous.Record(Node(old),17);previous.Record(Node(old),19);
        Assert.Equal(new int?[]{null,17,19},previous.Samples(Node(old)));
        Assert.Same(previous,history.For(old));
        Assert.False(history.For(fresh).Latest(Node(fresh)).Tested);
        history.For(fresh).Record(Node(fresh),67);
        history.Forget(old);
        Assert.Equal((true,(int?)67),history.For(fresh).Latest(Node(fresh)));
        Assert.False(history.For(old).Latest(Node(old)).Tested);
    }

    [Fact] public void SameProfileDifferentNodesKeepExistingBoundedTrends()
    {
        using var importer=new SubscriptionImporter();
        var record=importer.ImportText("A","https://alpha.invalid/sub",
            "proxies: [{name: first, type: http, server: one.invalid, port: 8080}, {name: second, type: http, server: two.invalid, port: 8081}]");
        var history=new SubscriptionNodeHistory(2);var current=history.For(record);
        var first=record.Nodes[0].Id;var second=record.Nodes[1].Id;
        current.Record(first,1);current.Record(second,null);current.Record(first,2);current.Record(first,3);
        Assert.Equal(new int?[]{2,3},current.Samples(first));
        Assert.Equal(new int?[]{null},current.Samples(second));
        Assert.Equal(.5,SubscriptionHealth.Fraction(record.Nodes,current));
    }

    [Fact] public async Task StaleSameIdRefreshCannotReadOldSessionAndReconnectRestores()
    {
        var old=Import("alpha","one");var fresh=Import("alpha","two",8081);
        var oldEndpoint=Endpoint(old);var session=new NodeProbeSession();
        int actual=0;Task<int?> Read(CancellationToken token){actual++;return Task.FromResult<int?>(25);}
        Assert.Equal(old.Id,fresh.Id);Assert.Equal(Node(old),Node(fresh));Assert.NotSame(old,fresh);
        Assert.True(oldEndpoint.ProviderNodeCounts.ContainsKey("provider-"+fresh.Id)); // old guard admits
        await Assert.ThrowsAsync<IOException>(()=>session.ReadAsync(oldEndpoint,old,()=>true,Read,CancellationToken.None));
        Assert.Equal(0,actual);
        session.Publish(oldEndpoint,new[]{old});
        Assert.True(session.Includes(oldEndpoint,old));Assert.False(session.Includes(oldEndpoint,fresh));
        Assert.Equal(25,await session.ReadAsync(oldEndpoint,old,()=>true,Read,CancellationToken.None));
        await Assert.ThrowsAsync<IOException>(()=>session.ReadAsync(oldEndpoint,fresh,()=>true,Read,CancellationToken.None));
        Assert.Equal(1,actual);
        session.Retire();var newEndpoint=Endpoint(fresh);
        Assert.False(session.Includes(oldEndpoint,old));Assert.False(session.Includes(newEndpoint,fresh));
        session.Publish(newEndpoint,new[]{fresh});
        Assert.False(session.Includes(oldEndpoint,fresh));Assert.False(session.Includes(newEndpoint,old));
        Assert.Equal(25,await session.ReadAsync(newEndpoint,fresh,()=>true,Read,CancellationToken.None));
        Assert.Equal(2,actual);
    }

    [Theory]
    [InlineData("no-provider")]
    [InlineData("different-provider")]
    [InlineData("wrong-count")]
    [InlineData("empty")]
    [InlineData("ambiguous-id")]
    [InlineData("different-endpoint-reference")]
    [InlineData("not-live")]
    public async Task UnverifiedSessionNeverIssuesRequest(string scenario)
    {
        var a=Import("alpha","one");var b=Import("beta","two");
        var changed=Import("alpha","three");var ep=Endpoint(a);var query=ep;
        var supplied=new[]{a};bool live=true;
        switch(scenario)
        {
            case "no-provider": ep=Endpoint();query=ep;break;
            case "different-provider":ep=Endpoint(b);query=ep;break;
            case "wrong-count":ep=new(42,false,new Dictionary<string,int>{{"provider-"+a.Id,2}});query=ep;break;
            case "empty":supplied=Array.Empty<SubscriptionRecord>();break;
            case "ambiguous-id":supplied=new[]{a,changed};break;
            case "different-endpoint-reference":query=ep with {};Assert.Equal(ep,query);Assert.NotSame(ep,query);break;
            case "not-live":live=false;break;
        }
        var session=new NodeProbeSession();session.Publish(ep,supplied);
        int calls=0;
        await Assert.ThrowsAsync<IOException>(()=>session.ReadAsync(query,a,()=>live,_=>{calls++;return Task.FromResult<int?>(20);},CancellationToken.None));
        Assert.Equal(0,calls);
    }

    [Theory]
    [InlineData("stop")]
    [InlineData("replace-endpoint")]
    [InlineData("same-endpoint-new-generation")]
    [InlineData("no-longer-live")]
    public async Task PendingProbeCannotReturnOldEvidenceAfterInvalidation(string scenario)
    {
        var a=Import("alpha","one");var b=Import("alpha","two");var ep=Endpoint(a);var session=new NodeProbeSession();
        session.Publish(ep,new[]{a});bool live=true;int calls=0;
        var entered=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release=new TaskCompletionSource<int?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var probe=session.ReadAsync(ep,a,()=>live,async _=>{calls++;entered.SetResult();return await release.Task;},CancellationToken.None);
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(2));
        switch(scenario)
        {
            case "stop":session.Retire();break;
            case "replace-endpoint":session.Retire();session.Publish(Endpoint(b),new[]{b});break;
            case "same-endpoint-new-generation":session.Publish(ep,new[]{a});break;
            case "no-longer-live":live=false;break;
        }
        release.SetResult(25);
        await Assert.ThrowsAsync<IOException>(async()=>await probe);
        Assert.Equal(1,calls);
    }

    [Fact] public async Task CallerCancellationDoesNotBecomeTimeoutOrIssueNewRequest()
    {
        var a=Import("alpha","one");var ep=Endpoint(a);var session=new NodeProbeSession();
        session.Publish(ep,new[]{a});using var token=new CancellationTokenSource();int calls=0;
        token.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>session.ReadAsync(ep,a,()=>true,_=>{calls++;return Task.FromResult<int?>(20);},token.Token));
        Assert.Equal(0,calls);
        using var next=new CancellationTokenSource();
        var entered=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release=new TaskCompletionSource<int?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var pending=session.ReadAsync(ep,a,()=>true,async _=>{calls++;entered.SetResult();return await release.Task;},next.Token);
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(2));next.Cancel();release.SetResult(20);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(async()=>await pending);
        Assert.Equal(1,calls);
    }

    [Fact] public async Task LoadedDistinctProvidersCanStillProbeOnceAndReportTimeout()
    {
        var a=Import("alpha","one");var b=Import("beta","two");var ep=Endpoint(a,b);var session=new NodeProbeSession();
        session.Publish(ep,new[]{a,b});int calls=0;
        Assert.Equal(41,await session.ReadAsync(ep,a,()=>true,_=>{calls++;return Task.FromResult<int?>(41);},CancellationToken.None));
        Assert.Null(await session.ReadAsync(ep,b,()=>true,_=>{calls++;return Task.FromResult<int?>(null);},CancellationToken.None));
        Assert.Equal(2,calls);
    }

    [Fact] public void StaleSessionReconnectFeedbackIsLocalized()
    {
        const string source="当前订阅版本不在已连接的会话中。请重新连接后再测速。";
        Assert.Equal(source,L.Translate(source,"zh-CN"));
        Assert.Equal("This subscription version is not loaded in the current session. Reconnect before testing.",L.Translate(source,"en"));
    }
}
