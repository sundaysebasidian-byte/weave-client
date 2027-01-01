namespace Weave.Windows.Core.Tests;

public sealed class NamedExitDashboardTests
{
    private const string G="00000000-0000-0000-0000-000000000001";
    private static SubscriptionRecord P(string id,string name,params string[] nodes)=>new() {
        Id=id,Name=name,Source="synthetic",Payload="",ProviderYaml="",
        Nodes=nodes.Select(n=>new ProxyNode{Id=n,Name=n,RawName=n,Protocol="http"}).ToList()
    };
    private static NamedExitGroup Group()=>new(G,"Two explicit sources",NamedExitStrategy.Failover,
        [NamedExitMember.Node("alpha","one"),NamedExitMember.Node("beta","two")]);
    private static ConnectionEndpoint Endpoint(params (string id,int count)[] providers)=>
        new(12345,false,providers.ToDictionary(p=>"provider-"+p.id,p=>p.count)) {UseSystemProxy=false};

    [Fact]
    public void ExactMultiProviderAppliedGroupDoesNotBorrowDraftOrClaimLeaf()
    {
        var sources=new[]{P("alpha","A","one","excluded"),P("beta","B","two")};
        var chosen=DashboardExitSelection.Named(false,false,G,[Group()],sources);
        Assert.Equal(DashboardExitKind.NamedGroup,chosen.Kind);
        Assert.Equal(2,chosen.NodeCount);
        Assert.Null(chosen.Node);Assert.Null(chosen.Profile);
        var active=Endpoint(("alpha",2),("beta",1),("independent-rule",3));
        var s=new SessionDashboardExit();s.Publish(active,chosen);
        var view=s.Resolve(true,active,false,null);
        Assert.NotNull(view);Assert.Equal(DashboardExitSource.Applied,view.Value.Source);
        Assert.Equal("Two explicit sources",view.Value.Selection.ProfileName);
        Assert.Equal(NamedExitStrategy.Failover,view.Value.Selection.GroupStrategy);
        Assert.Null(view.Value.LastTest(new SubscriptionNodeHistory()));
        Assert.Equal(DashboardExitSource.Unknown,s.Resolve(true,Endpoint(("alpha",2),("beta",1)),false,null)!.Value.Source);
    }

    [Fact]
    public void MissingProviderOrChangedCountCannotClaimAppliedGroup()
    {
        var sources=new[]{P("alpha","A","one","excluded"),P("beta","B","two")};
        var chosen=DashboardExitSelection.Named(false,false,G,[Group()],sources);
        var s=new SessionDashboardExit();
        foreach(var bad in new[]{Endpoint(("alpha",2)),Endpoint(("alpha",1),("beta",1)),Endpoint(("alpha",2),("beta",2))})
        {
            s.Publish(bad,chosen);
            Assert.Equal(DashboardExitKind.Unknown,s.Resolve(true,bad,false,null)!.Value.Selection.Kind);
        }
    }

    [Fact]
    public void StaleGroupMemberOrMissingGroupRemainsExplicitlyUnavailable()
    {
        var only=new[]{P("alpha","A","one")};
        foreach(var v in new[]{DashboardExitSelection.Named(false,false,G,[Group()],only),DashboardExitSelection.Named(false,false,G,[],only)})
        {
            Assert.Equal(DashboardExitKind.MissingNamedGroup,v.Kind);
            Assert.Equal(G,v.NamedGroupId);
            Assert.Empty(v.NamedProviderCounts);
        }
    }
}
