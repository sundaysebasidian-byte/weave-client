using Weave.Windows.Core;
using Xunit;

namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionNodeLabelsTests
{
    private static ProxyNode Node(string name) => new() { Id = "not-a-display-label", Name = name, Protocol = "vless" };

    [Fact]
    public void OriginalNamesRemainUntouchedWhenTheyAreDistinct()
    {
        Assert.Empty(SubscriptionNodeLabels.Build(Array.Empty<ProxyNode>()));
        Assert.Empty(SubscriptionNodeLabels.Build(new[] { Node("Tokyo") }));
        Assert.Empty(SubscriptionNodeLabels.Build(new[] { Node("Osaka"), Node("TOKYO"), Node("Tokyo") }));
    }

    [Fact]
    public void ExactCollisionsUseProviderOrderAndSkipReservedLiteralNames()
    {
        var nodes = new[] { Node("Tokyo"), Node("Tokyo"), Node("Paris"), Node("#1 Tokyo"), Node("#3 Tokyo") };

        var labels = SubscriptionNodeLabels.Build(nodes);

        Assert.Equal(new string?[] { "#2 Tokyo", "#4 Tokyo", null, null, null }, labels);
        Assert.Equal(new[] { "Tokyo", "Tokyo", "Paris", "#1 Tokyo", "#3 Tokyo" }, nodes.Select(node => node.Name));
    }

    [Fact]
    public void UnicodeDisplayNamesAreNotNormalizedOrTranslated()
    {
        var nodes = new[] { Node("é 北区"), Node("e\u0301 北区"), Node("é 北区") };

        var labels = SubscriptionNodeLabels.Build(nodes);

        Assert.Equal(new string?[] { "#1 é 北区", null, "#2 é 北区" }, labels);
    }
}
