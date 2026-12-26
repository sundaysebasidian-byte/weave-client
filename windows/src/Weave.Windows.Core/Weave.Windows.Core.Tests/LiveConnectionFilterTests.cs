namespace Weave.Windows.Core.Tests;

public sealed class LiveConnectionFilterTests
{
    private static readonly LiveConnection Row = new(Guid.Parse("c37ddc73-0199-464a-abb1-54579dc6eca1"),
        "demo.example", "Tcp", "DomainSuffix", 43197, 71255);

    [Theory]
    [InlineData("", true)]
    [InlineData("   ", true)]
    [InlineData("  DEMO.  ", true)]
    [InlineData("ample", true)]
    [InlineData("tCP", true)]
    [InlineData("suffix", true)]
    [InlineData("unknown", false)]
    [InlineData("c37ddc73", false)]
    [InlineData("43197", false)]
    [InlineData("71255", false)]
    public void SearchesOnlyVisibleLabels(string term, bool expected) =>
        Assert.Equal(expected, Row.MatchesInspectorFilter(term));

    [Fact]
    public void EmptyMetadataDoesNotPretendToMatchAUserTerm()
    {
        var missing = Row with { Host = "", Rule = "", Network = "" };
        Assert.True(missing.MatchesInspectorFilter(""));
        Assert.False(missing.MatchesInspectorFilter("tcp"));
    }
}
