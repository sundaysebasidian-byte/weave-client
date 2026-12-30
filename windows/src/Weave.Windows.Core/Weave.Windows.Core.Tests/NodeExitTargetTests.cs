namespace Weave.Windows.Core.Tests;

public sealed class NodeExitTargetTests
{
    private static ProxyNode Node(string id="fixture-node")=>new(){Id=id,Name="Shared display",RawName="raw-"+id,Protocol="http"};
    private static SubscriptionRecord Profile(string id="fixture")=>new(){Id=id,Name="Shared profile",Source="inline://synthetic",Payload="synthetic",ProviderYaml="synthetic",Nodes=[Node(),Node("other")]};

    [Theory]
    [InlineData("same",true)]
    [InlineData("rebuilt-list-same-nodes",true)]
    [InlineData("same-id-profile-replaced",false)]
    [InlineData("not-displayed-profile",false)]
    [InlineData("changed-default-profile",false)]
    [InlineData("duplicate-published-profile-id",false)]
    [InlineData("profile-removed",false)]
    [InlineData("same-id-node-replaced",false)]
    [InlineData("duplicate-node-id",false)]
    [InlineData("node-removed",false)]
    [InlineData("node-filtered-out",false)]
    [InlineData("duplicate-visible-row",false)]
    [InlineData("same-id-visible-other-object",false)]
    public void MenuTargetRequiresExactPublishedAndDisplayedIdentity(string scenario,bool expected)
    {
        var p=Profile();var n=p.Nodes[0];var target=new NodeExitTarget(p,n);
        SubscriptionRecord? configured=p,shown=p;var library=new List<SubscriptionRecord>{p};
        IEnumerable<ProxyNode?> visible=p.Nodes.ToArray();
        switch(scenario)
        {
            case "rebuilt-list-same-nodes":visible=p.Nodes.AsEnumerable().Reverse().ToArray();break;
            case "same-id-profile-replaced":library[0]=Profile();break;
            case "not-displayed-profile":shown=Profile("other");break;
            case "changed-default-profile":configured=Profile("other");break;
            case "duplicate-published-profile-id":library.Add(Profile());break;
            case "profile-removed":library.Clear();break;
            case "same-id-node-replaced":p.Nodes[0]=Node();break;
            case "duplicate-node-id":p.Nodes.Add(Node());break;
            case "node-removed":p.Nodes.Remove(n);break;
            case "node-filtered-out":visible=[p.Nodes[1]];break;
            case "duplicate-visible-row":visible=[n,n];break;
            case "same-id-visible-other-object":visible=[Node()];break;
        }
        Assert.Equal(expected,target.IsCurrent(configured,shown,library,visible));
    }
    [Fact]
    public void EmptyAndMissingIdentityCannotChooseDefault()
    {
        var p=Profile("");Assert.False(NodeExitTarget.IsCurrentProfile(p,[p]));Assert.False(NodeExitTarget.IsCurrentProfile(null,[p]));
        var withEmpty=Profile();var empty=Node("");withEmpty.Nodes.Add(empty);
        Assert.False(NodeExitTarget.IsCurrentNode(withEmpty,empty));Assert.False(NodeExitTarget.IsCurrentNode(withEmpty,null));
    }
    [Fact]
    public void EqualDisplayNamesDoNotCollapseDistinctExactNodes()
    {
        var p=Profile();Assert.True(NodeExitTarget.IsCurrentNode(p,p.Nodes[0]));Assert.True(NodeExitTarget.IsCurrentNode(p,p.Nodes[1]));
        Assert.False(NodeExitTarget.IsCurrentNode(p,Node()));
    }
}
