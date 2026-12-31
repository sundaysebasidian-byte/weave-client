using Weave.Windows;

namespace Weave.Windows.Core.Tests;

public sealed class TrayDraftTests
{
    [Fact]
    public void NativeApplyRequiresExactMenuEndpointDraftAndNoNewOperation()
    {
        var prefs = new Preferences(null,null,0,0,true,false,"");
        var record = new SubscriptionRecord { Id="a", Name="A", Source="synthetic", Payload="",ProviderYaml="" };
        var node = new ProxyNode { Id="n", Name="N", RawName="N", Protocol="ss" };
        var endpoint = new ConnectionEndpoint(12345,true,new Dictionary<string,int>());
        var draft = new TrayDraft(prefs,record,node,[],[]);
        var original = new TrayState(true,false,false,Endpoint:endpoint,NetworkRevision:4,QuickExitAvailable:true,ApplyDraft:draft);
        Assert.True(original.CanApply);
        Assert.True(original.SameApplyAction(original with { ApplyDraft=draft with {} }));
        Assert.False(original.SameApplyAction(original with { NetworkRevision=5 }));
        Assert.False(original.SameApplyAction(original with { Endpoint=endpoint with {} }));
        Assert.False(original.SameApplyAction(original with { ApplyDraft=draft with { Preference=prefs with { UseSystemProxy=false } } }));
        Assert.False(original.SameApplyAction(original with { ApplyDraft=draft with { Subscription=new() { Id=record.Id, Name=record.Name, Source=record.Source, Payload=record.Payload, ProviderYaml=record.ProviderYaml } } }));
        Assert.False(original.SameApplyAction(original with { ApplyDraft=draft with { Node=new() { Id=node.Id, Name=node.Name, RawName=node.RawName, Protocol=node.Protocol } } }));
        Assert.False(original.SameApplyAction(original with { Busy=true }));
        Assert.False(original.SameApplyAction(original with { Connected=false }));
        Assert.False(original.SameApplyAction(original with { ApplyDraft=null }));
        using var stop=new CancellationTokenSource();
        Assert.False(original.SameApplyAction(original with { ReconnectStopOwner=stop }));
    }
}
