namespace Weave.Windows.Core.Tests;

public sealed class ConnectionSelectionEpochTests
{
    [Fact]
    public void SameViewUneditedRefreshPreservesExactGuid()
    {
        var epoch = new ConnectionSelectionEpoch();
        var selected = Guid.NewGuid();
        var bookmark = epoch.Capture(selected);
        Assert.Equal(selected, epoch.Resolve(bookmark));
        Assert.Null(epoch.Resolve(null));
        Assert.Null(epoch.Resolve(epoch.Capture(null)));
    }

    [Theory]
    [InlineData(1)]
    [InlineData(2)]
    [InlineData(4)]
    public void AnyViewOrQueryExcursionInvalidatesPendingSelection(int changes)
    {
        var epoch = new ConnectionSelectionEpoch();
        var historical = epoch.Capture(Guid.NewGuid());
        for (var transition = 0; transition < changes; transition++) epoch.Invalidate();
        Assert.Null(epoch.Resolve(historical));
        var newlySelected = Guid.NewGuid();
        var next = epoch.Capture(newlySelected);
        Assert.Equal(newlySelected, epoch.Resolve(next));
        Assert.Null(epoch.Resolve(historical));
    }
}
