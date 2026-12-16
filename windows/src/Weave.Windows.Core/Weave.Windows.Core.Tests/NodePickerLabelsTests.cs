namespace Weave.Windows.Core.Tests;

public sealed class NodePickerLabelsTests
{
    private static ProxyNode Node(string name, int index = 0, string? raw = null)
        => new() { Name = name, RawName = raw ?? name, Protocol = "trojan", Id = "synthetic-shared-id", Index = index };

    [Fact]
    public void EqualNamesAreNumberedInProviderOrderAndSurviveSearchAndRanking()
    {
        var first = Node("Tokyo", 1, "🇯🇵 Tokyo");
        var second = Node("Tokyo", 2, "✨ Tokyo");
        var third = Node("Tokyo", 3, "🏎 Tokyo");
        var unique = Node("東京", 4);
        var labels = NodePickerLabels.Build(new[] { first, second, third, unique });

        // The same full-provider map is consulted by both the ranked shortcuts and the filtered table.
        Assert.Equal(new[] { "#3 Tokyo", "#1 Tokyo" }, new[] { labels[third], labels[first] });
        Assert.Equal("#2 Tokyo", labels[second]);
        Assert.False(labels.ContainsKey(unique));
        Assert.Equal(("Tokyo", "✨ Tokyo", "synthetic-shared-id"), (second.Name, second.RawName, second.Id));
        Assert.Equal("Tokyo", second.DisplayName);
    }

    [Fact]
    public void GeneratedHintsDoNotOverwriteLiteralProviderLabelsOrEachOther()
    {
        var catalog = new[] {
            Node("Tokyo"), Node("Tokyo"), Node("#1 Tokyo"), Node("#1 (2) Tokyo"),
            Node("(2) Tokyo"), Node("(2) Tokyo"), Node("#2 Tokyo"), Node("#2 (2) Tokyo"),
        };
        var labels = NodePickerLabels.Build(catalog);
        var rendered = catalog.Select(n => labels.GetValueOrDefault(n, n.Name)).ToArray();
        Assert.Equal(catalog.Length, rendered.Distinct(StringComparer.Ordinal).Count());
        Assert.Equal("#1 Tokyo", rendered[2]);
        Assert.Equal("#1 (2) Tokyo", rendered[3]);
        Assert.Equal("#2 Tokyo", rendered[6]);
        Assert.Equal("#2 (2) Tokyo", rendered[7]);
        Assert.StartsWith("#1 ", rendered[0]);
        Assert.StartsWith("#2 ", rendered[1]);
    }

    [Fact]
    public void AnIdenticalNameInAnotherProviderDoesNotStealAnOrdinal()
    {
        var firstProvider = new[] { Node("Paris"), Node("Paris") };
        var secondProvider = new[] { Node("Paris"), Node("PARIS") };
        var firstLabels = NodePickerLabels.Build(firstProvider);
        Assert.Equal("#1 Paris", firstLabels[firstProvider[0]]);
        Assert.Equal("#2 Paris", firstLabels[firstProvider[1]]);
        Assert.Same(NodePickerLabels.Empty, NodePickerLabels.Build(secondProvider));
    }

    [Fact]
    public void LargeProviderReservesAllOriginalLabelsWithoutChangingSearchText()
    {
        var nodes = Enumerable.Range(0, 12_000).Select(i => i switch
        {
            < 3_000 => Node("Tokyo", i, "Private fixture metadata not used by hint"),
            < 6_000 => Node($"#{i - 2_999} Tokyo", i),
            _ => Node($"Unique {i}", i),
        }).ToArray();
        var labels = NodePickerLabels.Build(nodes);
        Assert.Equal(3_000, labels.Count);
        Assert.Equal("#1 (2) Tokyo", labels[nodes[0]]);
        Assert.Equal("#3000 (2) Tokyo", labels[nodes[2_999]]);
        Assert.Equal(nodes.Length, nodes.Select(node => labels.GetValueOrDefault(node, node.Name)).Distinct(StringComparer.Ordinal).Count());
        Assert.Equal(3_000, nodes.Count(node => node.Name == "Tokyo"));
    }
}
