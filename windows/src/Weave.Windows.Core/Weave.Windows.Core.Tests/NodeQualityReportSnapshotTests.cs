namespace Weave.Windows.Core.Tests;

public sealed class NodeQualityReportSnapshotTests
{
    private static SubscriptionRecord Profile(string name = "Fixture / 订阅") => new()
        { Id = "fixture", Name = name, Source = "private-url", Payload = "private-payload", ProviderYaml = "private-yaml" };
    private static ConnectionEndpoint Endpoint() => new(32123, false, new Dictionary<string, int> { ["provider-fixture"] = 1 });
    private static readonly DateTimeOffset MeasuredAt = new(2026, 12, 27, 12, 34, 56, TimeSpan.Zero);
    private static NodeQualityRow Row(params int?[] samples) => NodeQualityMatrix.Summarize(new("private-controller-id", "Node A", "VLESS", samples));

    [Theory]
    [InlineData("all-current", true)]
    [InlineData("same-value-new-endpoint", false)]
    [InlineData("other-endpoint", false)]
    [InlineData("same-id-new-profile", false)]
    [InlineData("no-profile", false)]
    [InlineData("no-endpoint", false)]
    [InlineData("new-revision", false)]
    [InlineData("disconnected", false)]
    [InlineData("unpublished-profile", false)]
    [InlineData("not-loaded", false)]
    [InlineData("unusable-library", false)]
    public void RequiresExactCompletedScope(string scenario, bool expected)
    {
        var profile = Profile();
        var endpoint = Endpoint();
        var report = new NodeQualityReportSnapshot(endpoint, profile, 7, MeasuredAt, [Row(20, 30, 40)]);
        Assert.Equal(expected, report.Matches(
            scenario switch { "same-value-new-endpoint" => endpoint with { }, "other-endpoint" => endpoint with { MixedPort = 32124 }, "no-endpoint" => null, _ => endpoint },
            scenario switch { "same-id-new-profile" => Profile(), "no-profile" => null, _ => profile },
            scenario == "new-revision" ? 8 : 7, scenario != "disconnected", scenario != "unpublished-profile", scenario != "not-loaded", scenario != "unusable-library"));
    }

    [Fact]
    public void CompletedRowsAndLabelRemainFrozenAcrossASecondAttemptAndRename()
    {
        var profile = Profile(); var endpoint = Endpoint();
        var rows = new List<NodeQualityRow> { Row(20, 30, 40) };
        var report = new NodeQualityReportSnapshot(endpoint, profile, 7, MeasuredAt, rows);
        rows[0] = Row(null, null, null); rows.Clear(); profile.Name = "Renamed later";
        Assert.Equal("Fixture / 订阅", report.ProfileName); Assert.Equal(MeasuredAt, report.CompletedAt);
        Assert.Equal(30, Assert.Single(report.Rows).MedianLatencyMs);
        Assert.True(report.Matches(endpoint, profile, 7, true, true, true, true));
        Assert.DoesNotContain("Renamed later", report.Describe("en"));
    }

    [Theory]
    [InlineData("en", "Failed attempts 0 / 3 (0%)", 10, 20, 30)]
    [InlineData("en", "Failed attempts 1 / 3 (33%)", 40, null, 55)]
    [InlineData("en", "Failed attempts 2 / 3 (66%)", null, 84, null)]
    [InlineData("en", "Failed attempts 3 / 3 (100%)", 0, 65535, null)]
    [InlineData("zh-CN", "失败尝试 0 / 3 (0%)", 10, 20, 30)]
    [InlineData("zh-CN", "失败尝试 1 / 3 (33%)", 40, null, 55)]
    [InlineData("zh-CN", "失败尝试 2 / 3 (66%)", null, 84, null)]
    [InlineData("zh-CN", "失败尝试 3 / 3 (100%)", 0, 65535, null)]
    public void ShowsObservedAttemptDenominatorNotPacketLoss(string language, string expected, int? a, int? b, int? c)
    {
        var report = new NodeQualityReportSnapshot(Endpoint(), Profile(), 7, MeasuredAt, [Row(a, b, c)]);
        var text = Assert.Single(report.RowText(language)); var header = report.Describe(language);
        Assert.Contains(expected,text); Assert.Contains("Fixture / 订阅",header); Assert.Contains("2026",header); Assert.Contains("HTTPS",header);
        Assert.Contains(language == "en" ? "not packet loss" : "不是丢包率",header);
        Assert.Contains(language == "en" ? "throughput" : "吞吐量",header);
        Assert.DoesNotContain("Loss ",text); Assert.DoesNotContain("private-",header + text);
        if (report.Rows[0].SuccessfulSamples == 0) Assert.Contains("—", text);
        Assert.Equal(3,report.Rows[0].TotalSamples);
    }

    [Fact]
    public void EmptyAndAllFailedScopeNeverFabricateLatency()
    {
        var empty = new NodeQualityReportSnapshot(Endpoint(), Profile(), 7, MeasuredAt, []);
        Assert.Empty(empty.RowText("en")); Assert.Contains("0 nodes",empty.Describe("en"));
        var failed = new NodeQualityReportSnapshot(Endpoint(), Profile(), 7, MeasuredAt, [Row(null,null,null)]);
        Assert.Contains("Median — · P95 — · Jitter —", Assert.Single(failed.RowText("en")));
        Assert.Contains("Stability —", Assert.Single(failed.RowText("en")));
    }
}
