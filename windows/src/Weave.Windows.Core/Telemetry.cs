using System.Globalization;

namespace Weave.Windows.Core;

public enum LatencyTone { Untested, Good, Fair, Slow, Lost }

/// <summary>Maps a measured delay onto the four-bar signal glyph and a colour tone. Pure, so the glyph and the colour never disagree.</summary>
public static class LatencyScale
{
    // The same steps as Android and macOS.
    public static LatencyTone Tone(bool tested, int? milliseconds) =>
        !tested ? LatencyTone.Untested : milliseconds switch { null => LatencyTone.Lost, < 150 => LatencyTone.Good, < 400 => LatencyTone.Fair, _ => LatencyTone.Slow };
}

public static class RateFormat
{
    private static readonly CultureInfo Invariant = CultureInfo.InvariantCulture;

    /// <summary>"2.4", "MB/s". Large numbers lose the decimal so the digits never jitter in width.</summary>
    public static (string Value, string Unit) Parts(long bytesPerSecond)
    {
        var bytes = Math.Max(0, bytesPerSecond);
        if (bytes >= 1024 * 1024)
        {
            var mb = bytes / 1048576.0;
            return (mb >= 100 ? mb.ToString("F0", Invariant) : mb.ToString("F1", Invariant), "MB/s");
        }
        var kb = bytes / 1024.0;
        return (kb >= 100 ? kb.ToString("F0", Invariant) : kb.ToString("F1", Invariant), "KB/s");
    }

    public static string Format(long bytesPerSecond) { var (value, unit) = Parts(bytesPerSecond); return value + " " + unit; }

    /// <summary>Volume moved: "1.24", "GB".</summary>
    public static (string Value, string Unit) Total(long bytes)
    {
        bytes = Math.Max(0, bytes);
        // Preserve the existing binary unit convention and precision while
        // preventing large valid counters from growing into an oversized GB label.
        if (bytes >= 1L << 60) return ((bytes / (decimal)(1L << 60)).ToString("F2", Invariant), "EB");
        if (bytes >= 1L << 50) return ((bytes / (decimal)(1L << 50)).ToString("F2", Invariant), "PB");
        if (bytes >= 1L << 40) return ((bytes / (decimal)(1L << 40)).ToString("F2", Invariant), "TB");
        if (bytes >= 1L << 30) return ((bytes / (double)(1L << 30)).ToString("F2", Invariant), "GB");
        if (bytes >= 1L << 20) { var mb = bytes / (double)(1L << 20); return (mb >= 100 ? mb.ToString("F0", Invariant) : mb.ToString("F1", Invariant), "MB"); }
        return ((bytes / 1024.0).ToString("F0", Invariant), "KB");
    }

    /// <summary>Observed complete pair, summed without the display counter's saturation.
    /// At a component's representable ceiling, report a conservative lower bound.</summary>
    public static string? ExactTotalBytes(EngineTrafficTotals? totals)
    {
        if (totals is not { Download: >= 0, Upload: >= 0 } pair) return null;
        var sum = (ulong)pair.Download + (ulong)pair.Upload;
        var prefix = pair.Download == long.MaxValue || pair.Upload == long.MaxValue ? "≥" : "";
        return prefix + sum.ToString("N0", Invariant) + " B";
    }

    /// <summary>The running session on the home page: always hours, so the line never changes width.</summary>
    public static string Clock(TimeSpan span)
    {
        var total = (long)Math.Max(0, span.TotalSeconds);
        return $"{total / 3600:D2}:{total / 60 % 60:D2}:{total % 60:D2}";
    }

    public static string Duration(TimeSpan span)
    {
        var total = (int)Math.Max(0, span.TotalSeconds);
        var h = total / 3600; var m = total / 60 % 60; var s = total % 60;
        return h > 0 ? $"{h}:{m:D2}:{s:D2}" : $"{m:D2}:{s:D2}";
    }
}

/// <summary>Fixed-length history of the traffic rate, newest last. Feeds the live chart.</summary>
public sealed class TrafficSeries(int capacity = 60)
{
    private readonly long[] _down = new long[capacity];
    private readonly long[] _up = new long[capacity];
    private readonly double[] _sampleTime = new double[capacity];
    private int _start;
    private int _count;
    private double _elapsed;

    public int Capacity => capacity;
    public int Count => _count;
    // Count stops advancing when full; the renderer still needs to see each successful mutation.
    public long Revision { get; private set; }
    public long TotalDown { get; private set; }
    public long TotalUp { get; private set; }

    /// <summary>Records one sample and adds its volume to the session totals. <paramref name="seconds"/> is the time it represents.</summary>
    public void Add(long down, long up, double seconds = 2)
    {
        down = Math.Max(0, down); up = Math.Max(0, up);
        if (capacity <= 0 || !double.IsFinite(seconds) || seconds < 0) throw new ArgumentOutOfRangeException();
        var slot = (_start + _count) % capacity;
        if (_count == capacity) _start = (_start + 1) % capacity;
        else _count++;
        _elapsed += seconds;
        _sampleTime[slot] = _elapsed;
        _down[slot] = down; _up[slot] = up;
        Revision++;
        TotalDown += (long)(down * seconds); TotalUp += (long)(up * seconds);
    }

    public void Clear() { _start = 0; _count = 0; _elapsed = 0; TotalDown = 0; TotalUp = 0; Revision++; }

    private int Slot(int index) => (uint)index < (uint)_count ? (_start + index) % capacity : throw new ArgumentOutOfRangeException(nameof(index));
    public long LastDown => _count == 0 ? 0 : DownAt(_count - 1);
    public long LastUp => _count == 0 ? 0 : UpAt(_count - 1);
    public long DownAt(int index) => _down[Slot(index)];
    public long UpAt(int index) => _up[Slot(index)];
    public double SecondsAgo(int index) => _elapsed - _sampleTime[Slot(index)];

    /// <summary>Vertical scale shared by both lines: never below 256 KB/s so quiet links do not look busy.</summary>
    public double ScaleMax()
    {
        long peak = 256 * 1024;
        for (var i = 0; i < _count; i++) peak = Math.Max(peak, Math.Max(_down[i], _up[i]));
        return peak * 1.15;
    }

    public double[] NormalizedDown() => Normalize(_down);
    public double[] NormalizedUp() => Normalize(_up);

    private double[] Normalize(long[] source)
    {
        var scale = ScaleMax();
        var values = new double[_count];
        for (var i = 0; i < _count; i++) values[i] = source[Slot(i)] / scale;
        return values;
    }
}

/// <summary>Geometry for the live chart: points laid out right-aligned, then a Catmull-Rom curve expressed as cubic Béziers.</summary>
public static class ChartMath
{
    public readonly record struct Pt(double X, double Y);
    public readonly record struct Cubic(Pt Control1, Pt Control2, Pt End);

    public static Pt[] Layout(IReadOnlyList<double> normalized, int capacity, double width, double height, double top, double bottom)
    {
        var points = new Pt[normalized.Count];
        var offset = capacity - normalized.Count;
        for (var i = 0; i < points.Length; i++)
            points[i] = new((i + offset) * width / Math.Max(1, capacity - 1), height - bottom - Math.Clamp(normalized[i], 0, 1) * (height - top - bottom));
        return points;
    }

    public static Cubic[] Smooth(IReadOnlyList<Pt> p)
    {
        if (p.Count < 2) return [];
        var curves = new Cubic[p.Count - 1];
        for (var i = 0; i < curves.Length; i++)
        {
            Pt p0 = p[Math.Max(0, i - 1)], p1 = p[i], p2 = p[i + 1], p3 = p[Math.Min(p.Count - 1, i + 2)];
            curves[i] = new(new(p1.X + (p2.X - p0.X) / 6, p1.Y + (p2.Y - p0.Y) / 6),
                new(p2.X - (p3.X - p1.X) / 6, p2.Y - (p3.Y - p1.Y) / 6), p2);
        }
        return curves;
    }
}

/// <summary>Delay measurements per node kept for this run only. Shows a trend once a node has been measured more than once.</summary>
public sealed class NodeHistory(int capacity = 12)
{
    private readonly Dictionary<string, List<int?>> _samples = new(StringComparer.Ordinal);

    public void Record(string nodeId, int? milliseconds)
    {
        if (!_samples.TryGetValue(nodeId, out var list)) _samples[nodeId] = list = new();
        list.Add(milliseconds);
        if (list.Count > capacity) list.RemoveAt(0);
    }

    public IReadOnlyList<int?> Samples(string nodeId) => _samples.TryGetValue(nodeId, out var list) ? list : Array.Empty<int?>();
    public (bool Tested, int? Last) Latest(string nodeId) =>
        _samples.TryGetValue(nodeId, out var list) && list.Count > 0 ? (true, list[^1]) : (false, null);
    public void Forget(string nodeId) => _samples.Remove(nodeId);
    public void Clear() => _samples.Clear();
}

internal readonly record struct SubscriptionHealthCoverage(int Total, int Tested, int Responded)
{
    // Untested is neither a failure nor evidence of full-catalog health.
    internal double? CompleteFraction => Total > 0 && Tested == Total ? (double)Responded / Total : null;

    internal string ShortText(string language) => L.Format($"已测 {Tested}/{Total} · 响应 {Responded}", language);

    internal string Describe(string language) => L.Format(
        $"历史测速覆盖：{Tested}/{Total} 个节点已有记录；其中 {Responded} 个最近一次有响应。未测节点状态未知，不计为失败。此处不是实时连接状态。", language);
}

public static class SubscriptionHealth
{
    internal static SubscriptionHealthCoverage MeasureCoverage(IEnumerable<ProxyNode> nodes, NodeHistory history)
    {
        int total = 0, tested = 0, responded = 0;
        var seenTested = new HashSet<string>(StringComparer.Ordinal);
        HashSet<string>? ambiguous = null;
        foreach (var node in nodes)
        {
            total++;
            if (node is null || string.IsNullOrEmpty(node.Id)) continue;
            var (done, last) = history.Latest(node.Id);
            if (!done) continue;
            if (seenTested.Add(node.Id))
            { tested++; if (last.HasValue) responded++; }
            else
            {
                // History is keyed by ID. Two rows with the same ID cannot
                // establish either row's individual response evidence.
                ambiguous ??= new(StringComparer.Ordinal);
                if (ambiguous.Add(node.Id))
                { tested--; if (last.HasValue) responded--; }
            }
        }
        return new(total, tested, responded);
    }

    /// <summary>
    /// Share of a subscription's nodes that answered in the last measurement; null while nothing has been measured.
    /// A subscription with no node measured yet is "unknown", not "bad".
    /// </summary>
    public static double? Fraction(IEnumerable<ProxyNode> nodes, NodeHistory history)
    {
        int total = 0, tested = 0, alive = 0;
        foreach (var node in nodes)
        {
            total++;
            var (done, last) = history.Latest(node.Id);
            if (!done) continue;
            tested++;
            if (last is not null) alive++;
        }
        return tested == 0 || total == 0 ? null : (double)alive / tested;
    }
}
