namespace Weave.Windows.Core;

// The request generation changes for a new run or any selected-catalog change. The
// network revision changes for a reconnect or a change in the active network.
internal readonly record struct NodeQualityRunStamp(long RequestGeneration, long NetworkRevision);

internal sealed record NodeQualityProbe(string ControllerIdentity, string Name, string Protocol, IReadOnlyList<int?> Samples);

internal sealed record NodeQualityRow(
    string ControllerIdentity, string Name, string Protocol,
    int? MedianLatencyMs, int? P95LatencyMs, int? JitterMs,
    int FailedProbePercent, int SuccessfulSamples, int TotalSamples, int? StabilityScore);

internal static class NodeQualityMatrix
{
    internal const int RoundsPerNode = 3;

    // This plan is frozen by the caller on the UI thread in catalog order. A returning null means
    // there is no complete new matrix to publish. The Windows caller must read its current stamp
    // and call here on the same UI callback that replaces the displayed matrix.
    internal static IReadOnlyList<NodeQualityRow>? BuildCompleted(
        IReadOnlyList<string> expectedControllerIdentities, IReadOnlyList<NodeQualityProbe> observations,
        NodeQualityRunStamp captured, NodeQualityRunStamp current, CancellationToken cancellationToken)
    {
        if (captured != current || cancellationToken.IsCancellationRequested ||
            expectedControllerIdentities.Count == 0 || observations.Count != expectedControllerIdentities.Count)
            return null;

        var probes = new Dictionary<string, NodeQualityProbe>(observations.Count, StringComparer.Ordinal);
        foreach (var observation in observations)
        {
            if (observation.Samples.Count != RoundsPerNode || string.IsNullOrEmpty(observation.ControllerIdentity) ||
                !probes.TryAdd(observation.ControllerIdentity, observation))
                return null;
        }

        var rows = new List<NodeQualityRow>(expectedControllerIdentities.Count);
        foreach (var identity in expectedControllerIdentities)
        {
            // Removal also rejects a duplicated ID in the requested catalog. A display name
            // is not an ID: two different nodes can display exactly the same name.
            if (string.IsNullOrEmpty(identity) || !probes.Remove(identity, out var probe)) return null;
            rows.Add(Summarize(probe));
        }

        // LINQ ordering is stable; fully tied rows keep catalog order, not arrival order.
        var ordered = rows.OrderBy(row => row.StabilityScore is null)
            .ThenByDescending(row => row.StabilityScore)
            .ThenBy(row => row.MedianLatencyMs)
            .ThenBy(row => row.Name, StringComparer.Ordinal)
            .ToArray();
        return cancellationToken.IsCancellationRequested ? null : Array.AsReadOnly(ordered);
    }

    internal static NodeQualityRow Summarize(NodeQualityProbe probe)
    {
        if (probe.Samples.Count == 0) throw new ArgumentException("At least one probe attempt is required.", nameof(probe));
        var delays = new List<int>(probe.Samples.Count);
        long jumpTotal = 0;
        foreach (var attempt in probe.Samples)
        {
            if (attempt is not int delay || delay is < 1 or > 10_000) continue;
            if (delays.Count > 0) jumpTotal += Math.Abs(delay - delays[^1]);
            delays.Add(delay);
        }

        // Android uses the upper median; its P95 is the ceiling index over successes - 1.
        // Jitter is the truncated mean absolute jump between consecutive successes before sorting.
        var count = delays.Count;
        int? jitter = count < 2 ? null : (int)(jumpTotal / (count - 1));
        delays.Sort();
        int? median = count == 0 ? null : delays[count / 2];
        int? p95 = count == 0 ? null : delays[(int)(((long)(count - 1) * 95 + 99) / 100)];
        var failedPercent = (int)(((long)probe.Samples.Count - count) * 100 / probe.Samples.Count);
        int? score = median is { } ms ? Math.Clamp(100 - ms / 12 - (jitter ?? 0) / 4 - failedPercent * 2, 0, 100) : null;
        return new(probe.ControllerIdentity, probe.Name, probe.Protocol, median, p95, jitter,
            failedPercent, count, probe.Samples.Count, score);
    }
}
