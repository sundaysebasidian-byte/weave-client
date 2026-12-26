namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionChoiceTests
{
    private static SubscriptionRecord Record(string id, params ProxyNode[] nodes) =>
        new() { Id = id, Name = id, Source = "fixture", Payload = "", ProviderYaml = "", Nodes = nodes.ToList() };

    private static ProxyNode Node(string id, string name) => new() { Id = id, Name = name, Protocol = "ss" };

    [Fact]
    public void ReplacementResolvesExactNewObjectAfterReordering()
    {
        var previous = Node("fixed", "previous");
        var refreshed = Node("fixed", "renamed");
        var other = Node("other", "previous");
        var choice = new SubscriptionChoice("a", previous.Id);
        var record = Record("a", other, refreshed);
        var resolved = choice.Resolve(new[] { Record("b", previous), record });
        Assert.Same(record, resolved.Subscription);
        Assert.Same(refreshed, resolved.Node);
        Assert.NotSame(previous, resolved.Node);
    }

    [Fact]
    public void MissingNodeDoesNotFallBackToNameOrOtherProvider()
    {
        var record = Record("a", Node("new", "same name"));
        var resolved = new SubscriptionChoice("a", "fixed").Resolve(new[] { record, Record("b", Node("fixed", "same name")) });
        Assert.Same(record, resolved.Subscription);
        Assert.Null(resolved.Node);
    }

    [Fact]
    public void MissingProviderDoesNotResolveSharedNode()
    {
        var resolved = new SubscriptionChoice("missing", "shared").Resolve(new[] { Record("a", Node("shared", "node")) });
        Assert.Null(resolved.Subscription);
        Assert.Null(resolved.Node);
    }

    [Fact]
    public void AutomaticRemainsAutomaticEvenWhenNodesExist()
    {
        var record = Record("a", Node("first", "first"));
        var resolved = new SubscriptionChoice("a", null).Resolve(new[] { record });
        Assert.Same(record, resolved.Subscription);
        Assert.Null(resolved.Node);
    }

    [Fact]
    public void FixedAndChainResolveIndependentlyAcrossProviders()
    {
        var exit = Record("a", Node("shared", "exit"));
        var chain = Record("b", Node("shared", "entry"));
        var records = new[] { chain, exit };
        Assert.Same(exit.Nodes[0], new SubscriptionChoice("a", "shared").Resolve(records).Node);
        Assert.Same(chain.Nodes[0], new SubscriptionChoice("b", "shared").Resolve(records).Node);
    }

    [Fact]
    public void UnresolvedChoiceCanResolveAgainIfExactIdentityReturns()
    {
        var choice = new SubscriptionChoice("a", "fixed");
        Assert.Null(choice.Resolve(new[] { Record("a", Node("other", "fixed")) }).Node);
        var returned = Node("fixed", "returned");
        Assert.Same(returned, choice.Resolve(new[] { Record("a", returned) }).Node);
    }
}
