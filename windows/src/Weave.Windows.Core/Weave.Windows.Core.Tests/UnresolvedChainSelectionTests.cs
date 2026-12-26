namespace Weave.Windows.Core.Tests;

public sealed class UnresolvedChainSelectionTests
{
    [Theory]
    [InlineData("s", "n", null, null, "s", "n")]
    [InlineData("s", "n", "s", null, "s", "n")]
    [InlineData("s", "n", "s", "n", "s", "n")]
    [InlineData(null, null, null, null, null, null)]
    [InlineData(null, "orphan", null, null, null, null)]
    public void RestoreOnlyPairsANodeWithItsOwner(string? oldSub, string? oldNode, string? shownSub,
        string? shownNode, string? savedSub, string? savedNode)
    {
        var context = new UnresolvedChainSelection();
        context.Restore(oldSub, oldNode, shownSub, shownNode);
        Assert.Equal((savedSub, savedNode), context.ForStorage(shownSub, shownNode));
    }

    [Fact] public void SwitchingSubscriptionsNeverReusesTheOldNode()
    {
        var context = new UnresolvedChainSelection();
        context.Restore("missing", "node", null, null);
        context.SelectSubscription("other");
        Assert.Equal(("other", (string?)null), context.ForStorage("other", null));
        Assert.Equal(((string?)null, (string?)null), context.ForStorage(null, null));
    }

    [Fact] public void AvailableReplacementClearsTheMissingNode()
    {
        var context = new UnresolvedChainSelection();
        context.Restore("s", "missing", "s", null);
        context.SelectNode("new");
        Assert.Equal(("s", "new"), context.ForStorage("s", "new"));
        Assert.Equal(("s", (string?)null), context.ForStorage("s", null));
    }
}
