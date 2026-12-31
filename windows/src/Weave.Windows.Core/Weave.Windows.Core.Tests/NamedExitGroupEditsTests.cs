namespace Weave.Windows.Core.Tests;

public sealed class NamedExitGroupEditsTests
{
    const string A="00000000-0000-0000-0000-000000000001";
    const string B="00000000-0000-0000-0000-000000000002";
    const string C="00000000-0000-0000-0000-000000000003";
    private static SubscriptionRecord P(string id, params string[] ns)=>new() {
        Id=id,Name=id,Source="synthetic",Payload="",ProviderYaml="",
        Nodes=ns.Select(n=>new ProxyNode{Id=n,Name=n,RawName=n,Protocol="http"}).ToList()
    };
    private static NamedExitGroup Leaf(string id,string name,string p,string n)=>
        new(id,name,NamedExitStrategy.Failover,[NamedExitMember.Node(p,n)]);

    [Fact]
    public void NamedDefaultOrRuleCannotBeSilentlyDeleted()
    {
        var one=Leaf(A,"A","alpha","one");var two=Leaf(B,"B","alpha","two");
        var old=new NamedExitGroupSnapshot("r",[one,two]);var library=new[]{P("alpha","one","two")};
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupEdits.Prepare(old,[two],library,NamedExitGroupGraph.SelectionId(A),[]));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupEdits.Prepare(old,[two],library,null,[RouteTarget.NamedGroup(A)]));
        Assert.Equal(B,Assert.Single(NamedExitGroupEdits.Prepare(old,[two],library,null,[])).Id);
    }

    [Fact]
    public void ExistingStaleGroupDoesNotPreventUnrelatedValidEditButNeverWidens()
    {
        var stale=Leaf(A,"stale","missing","one");var one=Leaf(B,"B","alpha","two");
        var old=new NamedExitGroupSnapshot("r",[stale,one]);var library=new[]{P("alpha","two")};
        var next=NamedExitGroupEdits.Prepare(old,[stale,one with {Name="changed"}],library,null,[]);
        Assert.Equal(stale.Members,next[0].Members);Assert.Equal("changed",next[1].Name);
        Assert.NotSame(one.Members,next[1].Members);
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupEdits.Prepare(old,[stale,one with {Members=[NamedExitMember.Node("alpha","gone")]}],library,null,[]));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupEdits.Prepare(old,[stale,one,new(C,"nested stale",NamedExitStrategy.Failover,[NamedExitMember.Group(A)])],library,null,[]));
    }

    [Fact]
    public void ParentReferenceCannotBeDeletedWithChildStillPresent()
    {
        var one=Leaf(A,"A","alpha","one");var parent=new NamedExitGroup(B,"parent",NamedExitStrategy.Failover,[NamedExitMember.Group(A)]);
        var old=new NamedExitGroupSnapshot("r",[one,parent]);
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupEdits.Prepare(old,[parent],[P("alpha","one")],null,[]));
    }
}
