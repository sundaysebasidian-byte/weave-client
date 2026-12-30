namespace Weave.Windows.Core;

/// <summary>Range of observed latency only; lost probes remain separate outcomes.</summary>
internal static class LatencyTrendScale
{
    internal static (double Min, double Span) Range(IReadOnlyList<int?> samples)
    {
        // A zero-or-all-lost history has no observed numeric minimum. The
        // renderer treats each loss as the worst outcome, never as zero ms.
        double min = 0, max = 0;
        bool observed = false;
        for (int i = 0; i < samples.Count; i++)
        {
            if (samples[i] is not { } value) continue;
            if (!observed) { min = max = value; observed = true; }
            else { min = Math.Min(min, value); max = Math.Max(max, value); }
        }
        return (min, Math.Max(1, max - min));
    }
}
