namespace Weave.Windows.Core;

// A completed three-round observation, not a new run or live connection health.
// Its lifetime deliberately excludes request generation: another pending/stopped
// test of the same session must not destroy the last complete result.
internal sealed class NodeQualityReportSnapshot
{
    internal NodeQualityReportSnapshot(ConnectionEndpoint endpoint, SubscriptionRecord profile,
        long networkRevision, DateTimeOffset completedAt, IReadOnlyList<NodeQualityRow> rows, NodeProbePlan? plan = null)
    {
        Endpoint = endpoint;
        Profile = profile;
        ProfileName = profile.Name;
        NetworkRevision = networkRevision;
        CompletedAt = completedAt;
        Rows = Array.AsReadOnly(rows.ToArray());
        if (plan is not null && Rows.Count != plan.Nodes.Count)
            throw new ArgumentException("Report rows must match the captured cohort size.", nameof(rows));
        CatalogCount = plan?.CatalogCount ?? Rows.Count;
        Filtered = plan?.Filtered ?? false;
    }

    internal ConnectionEndpoint Endpoint { get; }
    internal SubscriptionRecord Profile { get; }
    internal string ProfileName { get; }
    internal long NetworkRevision { get; }
    internal DateTimeOffset CompletedAt { get; }
    internal IReadOnlyList<NodeQualityRow> Rows { get; }
    internal int CatalogCount { get; }
    internal bool Filtered { get; }

    internal bool Matches(ConnectionEndpoint? endpoint, SubscriptionRecord? profile, long networkRevision,
        bool connected, bool publishedProfile, bool loadedProfile, bool usableLibrary) =>
        connected && publishedProfile && loadedProfile && usableLibrary &&
        ReferenceEquals(Endpoint, endpoint) && ReferenceEquals(Profile, profile) && NetworkRevision == networkRevision;

    internal string Describe(string language) =>
        L.Format($"订阅：{ProfileName} · {Rows.Count} 个节点\n完整测速快照：{CompletedAt.ToLocalTime():yyyy-MM-dd HH:mm:ss zzz}\n每个节点 {NodeQualityMatrix.RoundsPerNode} 次 HTTPS 延迟测试；失败尝试不是丢包率。延迟和抖动只统计成功的响应，排行不是实时网络质量或吞吐量。", language) +
        (Filtered ? "\n" + L.Format($"筛选时的 {Rows.Count} / {CatalogCount} 个节点；此排行不代表整个订阅。", language) : "");

    internal string[] RowText(string language)
    {
        string ms(int? value) => value is int n ? $"{n} ms" : "—";
        string number(int? value) => value?.ToString() ?? "—";
        return Rows.Select((row, i) =>
            $"{i + 1}. {row.Name} ({row.Protocol})\n" +
            L.Format($"中位数 {ms(row.MedianLatencyMs)} · P95 {ms(row.P95LatencyMs)} · 抖动 {ms(row.JitterMs)}", language) + "\n" +
            L.Format($"失败尝试 {row.TotalSamples - row.SuccessfulSamples} / {row.TotalSamples} ({row.FailedProbePercent}%) · 稳定性 {number(row.StabilityScore)}", language)).ToArray();
    }
}
