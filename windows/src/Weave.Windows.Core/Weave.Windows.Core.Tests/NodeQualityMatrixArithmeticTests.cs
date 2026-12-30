namespace Weave.Windows.Core.Tests;

public sealed class NodeQualityMatrixArithmeticTests
{
    private static readonly NodeQualityRunStamp Stamp = new(17, 4);

    [Fact]
    public void AndroidJitterTruncatesAndUsesArrivalOrder()
    {
        var row = NodeQualityMatrix.Summarize(Probe("a", "A", 40, 44, 47));
        Assert.Equal(44, row.MedianLatencyMs);
        Assert.Equal(47, row.P95LatencyMs);
        Assert.Equal(3, row.JitterMs);
        Assert.Equal(97, row.StabilityScore);
        Assert.Equal(0, row.FailedProbePercent);

        var unsorted = NodeQualityMatrix.Summarize(Probe("a", "A", 40, 47, 44));
        Assert.Equal(5, unsorted.JitterMs);
        Assert.Equal(44, unsorted.MedianLatencyMs);
    }

    [Fact]
    public void FailureDoesNotBecomeDelayAndDoesNotBreakSuccessToSuccessJitter()
    {
        var row = NodeQualityMatrix.Summarize(Probe("a", "A", 40, null, 55));
        Assert.Equal(55, row.MedianLatencyMs);
        Assert.Equal(55, row.P95LatencyMs);
        Assert.Equal(15, row.JitterMs);
        Assert.Equal(2, row.SuccessfulSamples);
        Assert.Equal(3, row.TotalSamples);
        Assert.Equal(33, row.FailedProbePercent);
        Assert.Equal(27, row.StabilityScore);
    }

    [Fact]
    public void NativeSentinelsAndAllFailureDoNotGetAFabricatedScore()
    {
        var row = NodeQualityMatrix.Summarize(Probe("a", "A", 0, 65_535, 10_001));
        Assert.Null(row.MedianLatencyMs);
        Assert.Null(row.P95LatencyMs);
        Assert.Null(row.JitterMs);
        Assert.Null(row.StabilityScore);
        Assert.Equal(0, row.SuccessfulSamples);
        Assert.Equal(100, row.FailedProbePercent);
    }

    [Fact]
    public void BoundaryLatencyAndScoreClampAreDistinctFromMissingScore()
    {
        var row = NodeQualityMatrix.Summarize(Probe("a", "A", 1, 10_000, -1));
        Assert.Equal(2, row.SuccessfulSamples);
        Assert.Equal(10_000, row.MedianLatencyMs);
        Assert.Equal(9_999, row.JitterMs);
        Assert.Equal(0, row.StabilityScore);

        var one = NodeQualityMatrix.Summarize(Probe("a", "A", null, 84, null));
        Assert.Equal(1, one.SuccessfulSamples);
        Assert.Equal(66, one.FailedProbePercent);
        Assert.Null(one.JitterMs);
    }

    [Fact]
    public void P95UsesAndroidCeilingOverLastIndexRatherThanNearestRank()
    {
        var values = Enumerable.Range(1, 20).Select(delay => (int?)delay).ToArray();
        var row = NodeQualityMatrix.Summarize(Probe("a", "A", values));
        Assert.Equal(11, row.MedianLatencyMs);
        Assert.Equal(20, row.P95LatencyMs);
        Assert.Equal(1, row.JitterMs);
    }

    [Fact]
    public void RanksScoredNodesFirstAndFullTiesInCatalogOrderNotArrivalOrder()
    {
        var rows = Build(["first", "second", "all-fail", "weak", "high"],
            [Probe("second", "same", 70, 70, 70), Probe("high", "z", 20, 20, 20),
             Probe("weak", "a", 50, null, null), Probe("all-fail", "a", null, null, null),
             Probe("first", "same", 70, 70, 70)]);
        Assert.NotNull(rows);
        Assert.Equal(new[] { "high", "first", "second", "weak", "all-fail" }, rows.Select(row => row.ControllerIdentity));
        Assert.Equal(0, rows[3].StabilityScore);
        Assert.Null(rows[4].StabilityScore);
    }

    [Fact]
    public void UsesLatencyAndOrdinalDisplayNameForDifferentTies()
    {
        var rows = Build(["slowest", "A", "B"],
            [Probe("B", "b", 81, 81, 81), Probe("A", "A", 81, 81, 81), Probe("slowest", "0", 83, 83, 83)]);
        Assert.NotNull(rows);
        Assert.Equal(new[] { "A", "B", "slowest" }, rows.Select(row => row.ControllerIdentity));
    }

    [Fact]
    public void AllFailedRunPublishesCompletedRowsButPartialOrUnknownIdentitiesDoNot()
    {
        var allFailed = Probe("a", "A", null, null, null);
        var rows = Build(["a"], [allFailed]);
        Assert.NotNull(rows);
        Assert.Null(Assert.Single(rows).StabilityScore);
        Assert.Null(Build(["a"], [Probe("a", "A", null, null)]));
        Assert.Null(Build(["a", "b"], [allFailed]));
        Assert.Null(Build(["b"], [allFailed]));
        Assert.Null(Build([], []));
    }

    [Fact]
    public void DuplicateControllerIdentitiesNeverCreditTwoNodesWithOneMeasurement()
    {
        var a = Probe("a", "same", 30, 30, 30);
        var b = Probe("b", "same", 40, 40, 40);
        Assert.Null(Build(["a", "b"], [a, a]));
        Assert.Null(Build(["a", "a"], [a, b]));
        Assert.NotNull(Build(["a", "b"], [a, b]));
    }

    [Fact]
    public void CancelledOrStaleGenerationOrNetworkNeverReturnsPublishableRows()
    {
        var ready = new[] { Probe("a", "A", 50, 60, 70) };
        Assert.Null(NodeQualityMatrix.BuildCompleted(["a"], ready, Stamp, Stamp with { NetworkRevision = 5 }, default));
        Assert.Null(NodeQualityMatrix.BuildCompleted(["a"], ready, Stamp, Stamp with { RequestGeneration = 18 }, default));
        Assert.Null(NodeQualityMatrix.BuildCompleted(["a"], ready, Stamp, Stamp, new CancellationToken(true)));
        Assert.NotNull(NodeQualityMatrix.BuildCompleted(["a"], ready, Stamp, Stamp, default));
    }

    private static IReadOnlyList<NodeQualityRow>? Build(string[] ids, NodeQualityProbe[] observations) =>
        NodeQualityMatrix.BuildCompleted(ids, observations, Stamp, Stamp, default);

    private static NodeQualityProbe Probe(string id, string name, params int?[] samples) =>
        new(id, name, "ss", samples);
}
