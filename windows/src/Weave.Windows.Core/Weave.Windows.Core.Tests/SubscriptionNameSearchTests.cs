using Xunit;

namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionNameSearchTests
{
    [Theory]
    [InlineData("", "Tokyo Relay", true)]
    [InlineData("　\t ", "Tokyo Relay", true)]
    [InlineData("Tokyo rELay", "Tokyo Relay", true)]
    [InlineData("relay Tokyo", "Tokyo Relay", true)]
    [InlineData("东京 Cafe", "东京 Cafe Alpha", true)]
    [InlineData("東京　Ｃａｆｅ", "東京 Cafe Alpha", true)]
    [InlineData("東京 Cafe", "東京 Café Alpha", false)]
    [InlineData("alpha alpha", "Alpha", true)]
    [InlineData("fixture 42", "Fixture 420", true)]
    [InlineData("fixture 42", "Fixture 142", false)]
    [InlineData("fixture ４２", "Fixture 42", true)]
    [InlineData("42", "Fixture 142", true)]
    [InlineData("east 42", "West 42", false)]
    [InlineData("private-source", "Tokyo Relay", false)]
    [InlineData("🐱 西", "🐱 西站", true)]
    public void EveryTermMatchesSingleVisibleName(string query, string name, bool expected) =>
        Assert.Equal(expected, new SubscriptionNameSearch(query).Matches(name));

    [Fact]
    public void ProjectionRetainsSourceOrderAndNeverMutatesRecords()
    {
        var names = Enumerable.Range(0, 1200).Select(i => $"Provider group-{i % 12} unit {i}").ToArray();
        var query = new SubscriptionNameSearch("Provider group-1");
        var matches = names.Where(query.Matches).ToArray();
        Assert.Equal(names.Where(name => name.Contains("group-1", StringComparison.Ordinal)), matches);
        Assert.Equal(300, matches.Length);
        Assert.Equal("Provider group-0 unit 0", names[0]);
        Assert.Equal("Provider group-11 unit 1199", names[^1]);
    }
}