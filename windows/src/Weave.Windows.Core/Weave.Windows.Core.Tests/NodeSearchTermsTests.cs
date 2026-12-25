using Xunit;
namespace Weave.Windows.Core.Tests;
public sealed class NodeSearchTermsTests
{
    private static readonly ProxyNode Japanese = new() { Id = "private-id-not-a-search-term", Name = "东京 03", RawName = "🇯🇵 东京 03", Protocol = "VLESS" };
    [Theory]
    [InlineData("🇯🇵", true)]
    [InlineData("🇯🇵 东京", true)]
    [InlineData("东京", true)]
    [InlineData("jApAn", true)]
    [InlineData("日本", true)]
    [InlineData("jp", true)]
    [InlineData("VlEsS", true)]
    [InlineData("Singapore", false)]
    [InlineData("Other", false)]
    [InlineData("private-id", false)]
    public void MatchesVisibleNamesProtocolOriginalFlagAndBilingualRegion(string term, bool expected) =>
        Assert.Equal(expected, NodeRegion.MatchesSearch(Japanese, NodeRegion.Code(Japanese), term));

    [Theory]
    [InlineData("Other", true)]
    [InlineData("其他", true)]
    [InlineData("Japan", false)]
    public void UnclassifiedUsesTheNamesShownOnTheOtherChip(string term, bool expected)
    {
        var row = new ProxyNode { Id = "private", Name = "Example relay", Protocol = "vless" };
        Assert.Equal(expected, NodeRegion.MatchesSearch(row, NodeRegion.Code(row), term));
    }
}
