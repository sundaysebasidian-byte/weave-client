namespace Weave.Windows.Core.Tests;

public sealed class NamedExitGroupGraphTests
{
    private static string Id(int n) => new Guid(n,0,0,new byte[8]).ToString("D");
    private static NamedExitMember N(string p, string n) => NamedExitMember.Node(p,n);
    private static NamedExitMember G(int n) => NamedExitMember.Group(Id(n));
    private static NamedExitGroup Group(int id, NamedExitStrategy strategy, params NamedExitMember[] members) =>
        new(Id(id), "Group "+id, strategy, members, strategy == NamedExitStrategy.Select ? members[^1] : null);
    private static SubscriptionRecord Source(string id, params string[] names) => new()
    {
        Id=id, Name=id, Source="synthetic", Payload="",ProviderYaml="",
        Nodes=names.Select(name=>new ProxyNode{Id=name,Name=name,RawName=name,Protocol="http"}).ToList()
    };

    [Fact]
    public void CrossProviderNestedGraphKeepsExactLeavesAuthoredFallbackAndExplicitSelection()
    {
        var group1=Group(1, NamedExitStrategy.Failover,N("a","a2"),N("b","b1"));
        var group3=Group(3, NamedExitStrategy.Latency,N("a","a1"));
        var group2=Group(2, NamedExitStrategy.Select,G(3),G(1));
        var result=NamedExitGroupGraph.Resolve([group1,group2,group3],[Id(2)],[Source("a","a1","a2","unselected"),Source("b","b1","b2")]);
        Assert.Equal(new[]{"a","b"},result.RequiredSubscriptions);
        Assert.Equal(new[]{("a","a1"),("a","a2"),("b","b1")},result.Leaves.Select(l=>(l.SubscriptionId,l.NodeId)));
        Assert.Equal(new[]{Id(3),Id(1),Id(2)},result.Groups.Select(g=>g.Id));
        Assert.Equal(new[]{NamedExitGroupGraph.RuntimeLeaf("a","a2"),NamedExitGroupGraph.RuntimeLeaf("b","b1")},result.Groups[1].Members);
        Assert.Equal(new[]{NamedExitGroupGraph.RuntimeGroup(Id(1)),NamedExitGroupGraph.RuntimeGroup(Id(3))},result.Groups[2].Members);
        Assert.Equal(result.Groups[2].Members[0],result.Groups[2].RequiredSelection);
        Assert.NotEqual(NamedExitGroupGraph.RuntimeLeaf("a-b","c"),NamedExitGroupGraph.RuntimeLeaf("a","b-c"));
        Assert.DoesNotContain(result.Leaves,l=>l.NodeId is "unselected" or "b2");
    }

    [Fact]
    public void MissingActiveMemberFailsClosedWhileUnrelatedStaleGroupRemainsEditable()
    {
        var stale=Group(1,NamedExitStrategy.Latency,N("a","old"),N("b","b1"));
        var good=Group(2,NamedExitStrategy.LoadBalance,N("a","a1"),N("b","b1"));
        SubscriptionRecord[] providers=[Source("a","a1","new"),Source("b","b1")];
        Assert.Single(NamedExitGroupGraph.Resolve([stale,good],[Id(2)],providers).Groups);
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Resolve([stale,good],[Id(1)],providers));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Resolve([good],[Id(99)],providers));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Resolve([good],[Id(2)],[Source("a","a1","a1"),Source("b","b1")]));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Resolve([good],[Id(2)],[Source("a","a1"),Source("a","a1"),Source("b","b1")]));
    }

    [Fact]
    public void DepthBoundChecksSharedLongPathEvenIfChildWasAlreadyVisited()
    {
        var leaf=Group(1,NamedExitStrategy.Latency,N("p","a"),N("p","b"));
        var a=Group(2,NamedExitStrategy.Failover,G(1));
        var b=Group(3,NamedExitStrategy.Failover,G(2));
        var c=Group(4,NamedExitStrategy.Failover,G(3));
        Assert.Equal(4,NamedExitGroupGraph.Validate([leaf,a,b,c]).Count);
        var d=Group(5,NamedExitStrategy.Failover,G(4));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Validate([leaf,a,b,c,d]));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Validate([d,c,b,a,leaf]));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Validate([a with {Members=[G(2)]},leaf]));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Validate([a,b with {Members=[G(2),G(3)]},leaf]));
    }

    [Fact]
    public async Task StrictBrokerWireAcceptsOnlyOptionalNullFieldsAndRequiresRealMemberKind()
    {
        var node=N("p","a");var child=G(1);
        foreach(var member in new[]{node,child})
        {
            using var stream=new MemoryStream();
            await BrokerWire.WriteAsync(stream,member,default);
            stream.Position=0;
            Assert.Equal(member,await BrokerWire.ReadAsync<NamedExitMember>(stream,default));
        }
        using var missing=new MemoryStream();
        await BrokerWire.WriteAsync(missing,new{subscriptionId="p",nodeId="a"},default);
        missing.Position=0;
        await Assert.ThrowsAsync<System.Text.Json.JsonException>(()=>BrokerWire.ReadAsync<NamedExitMember>(missing,default));
        using var wrong=new MemoryStream();
        await BrokerWire.WriteAsync(wrong,new{kind="Node",groupId=Id(1)},default);
        wrong.Position=0;
        var decoded=Assert.IsType<NamedExitMember>(await BrokerWire.ReadAsync<NamedExitMember>(wrong,default));
        var invalid=Group(1,NamedExitStrategy.Select,decoded);
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Validate([invalid]));
    }

    [Fact]
    public void MalformedGroupsCannotBeAdmitted()
    {
        var good=Group(1,NamedExitStrategy.Select,N("p","a"),N("p","b"));
        NamedExitGroup[] bad =
        [
            good with {Id="DEFAULT"},
            good with {Name="   "},
            good with {Name="unsafe\nname"},
            good with {Selection=null},
            good with {Selection=N("p","c")},
            good with {Strategy=(NamedExitStrategy)99},
            good with {Strategy=NamedExitStrategy.Failover},
            good with {Members=[N("p","a"),N("p","a")]},
            good with {Members=[]},
            good with {Members=[N("p","a"),G(99)]},
            good with {Members=[N("p","a"),new((NamedExitMemberKind)99,null,null,null)]},
            good with {Members=[N("p","a"),new(NamedExitMemberKind.Node,"p","b",Id(1))]},
            good with {Members=[N(NamedExitGroupGraph.SelectionId(Id(1)),"a"),N("p","b")]},
        ];
        foreach(var row in bad) Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Validate([row]));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Validate([good,good with { Id=Id(2),Name=good.Name.ToUpperInvariant() }]));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Validate(Enumerable.Range(1,33).Select(i=>Group(i,NamedExitStrategy.Latency,N("p","a"),N("p","b"))).ToArray()));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.Validate([good with { Members=Enumerable.Range(0,129).Select(i=>N("p",i.ToString())).ToArray() }]));
        Assert.Equal(Id(1),NamedExitGroupGraph.SelectedGroup(NamedExitGroupGraph.SelectionId(Id(1))));
        Assert.Null(NamedExitGroupGraph.SelectedGroup("legacy-profile"));
        Assert.Throws<InvalidDataException>(()=>NamedExitGroupGraph.SelectedGroup(NamedExitGroupGraph.SelectionPrefix+"bogus"));
    }
}
