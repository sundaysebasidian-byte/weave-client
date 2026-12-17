using System.Globalization;

namespace Weave.Windows.Core;

public enum LatencyTone { Untested, Good, Fair, Slow, Lost }

/// <summary>Maps a measured delay onto the four-bar signal glyph and a colour tone. Pure, so the glyph and the colour never disagree.</summary>
public static class LatencyScale
{
    /// <summary>0 = untested or unreachable, 1 = slow ... 4 = excellent.</summary>
    public static int Level(int? milliseconds) => milliseconds switch { null => 0, < 45 => 4, < 100 => 3, < 170 => 2, _ => 1 };

    public static LatencyTone Tone(bool tested, int? milliseconds) =>
        !tested ? LatencyTone.Untested : milliseconds switch { null => LatencyTone.Lost, < 100 => LatencyTone.Good, < 200 => LatencyTone.Fair, _ => LatencyTone.Slow };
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
        if (bytes >= 1L << 30) return ((bytes / (double)(1L << 30)).ToString("F2", Invariant), "GB");
        if (bytes >= 1L << 20) { var mb = bytes / (double)(1L << 20); return (mb >= 100 ? mb.ToString("F0", Invariant) : mb.ToString("F1", Invariant), "MB"); }
        return ((bytes / 1024.0).ToString("F0", Invariant), "KB");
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
        TotalDown += (long)(down * seconds); TotalUp += (long)(up * seconds);
    }

    public void Clear() { _start = 0; _count = 0; _elapsed = 0; TotalDown = 0; TotalUp = 0; }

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

/// <summary>Bounded in-memory measurements for this run, scoped to live subscription and node objects.</summary>
public sealed class NodeHistory(int capacity = 12)
{
    private readonly System.Runtime.CompilerServices.ConditionalWeakTable<SubscriptionRecord, NodeProbeSamples> _owners = new();

    public NodeProbeSamples? For(SubscriptionRecord? owner) =>
        owner is not null && _owners.TryGetValue(owner, out var samples) ? samples : null;

    public void Record(SubscriptionRecord owner, ProxyNode node, int? milliseconds)
    {
        if (!_owners.TryGetValue(owner, out var samples))
            samples = _owners.GetValue(owner, _ => new NodeProbeSamples(capacity));
        samples.Record(node, milliseconds);
    }

    public void Forget(SubscriptionRecord owner) => _owners.Remove(owner);
    public void Clear() => _owners.Clear();
}

public sealed class NodeProbeSamples
{
    private readonly int _capacity;
    private readonly System.Runtime.CompilerServices.ConditionalWeakTable<ProxyNode, List<int?>> _nodes = new();

    internal NodeProbeSamples(int capacity) => _capacity = Math.Max(1, capacity);

    internal void Record(ProxyNode node, int? milliseconds)
    {
        var list = _nodes.GetValue(node, static _ => new());
        list.Add(milliseconds);
        if (list.Count > _capacity) list.RemoveAt(0);
    }

    public (bool Tested, int? Last, IReadOnlyList<int?> Samples) Read(ProxyNode node) =>
        _nodes.TryGetValue(node, out var samples) && samples.Count > 0
            ? (true, samples[^1], samples) : (false, null, Array.Empty<int?>());
}

/// <summary>Detached presentation snapshot, only produced on demand for the open history panel.</summary>
public sealed record NodeProbeSnapshot(int?[] NewestFirst, int Replied, int? Minimum, double? Median, int? Maximum)
{
    public static NodeProbeSnapshot Create(IReadOnlyList<int?> samples)
    {
        if (samples.Count == 0) return new([], 0, null, null, null);
        var newest = new int?[samples.Count];
        var good = new List<int>(samples.Count);
        for (var i = 0; i < newest.Length; i++)
        {
            var value = samples[newest.Length - i - 1];
            newest[i] = value;
            if (value is { } received) good.Add(received);
        }
        if (good.Count == 0) return new(newest, 0, null, null, null);
        good.Sort();
        var middle = good.Count / 2;
        var median = good.Count % 2 == 0 ? ((long)good[middle - 1] + good[middle]) / 2.0 : good[middle];
        return new(newest, good.Count, good[0], median, good[^1]);
    }
}

public static class SubscriptionHealth
{
    /// <summary>
    /// Share of a subscription's nodes that answered in the last measurement; null while nothing has been measured.
    /// A subscription with no node measured yet is "unknown", not "bad".
    /// </summary>
    public static double? Fraction(SubscriptionRecord record, NodeHistory history)
    {
        if (history.For(record) is not { } scope) return null;
        int tested = 0, alive = 0;
        foreach (var node in record.Nodes)
        {
            var (done, last, _) = scope.Read(node);
            if (!done) continue;
            tested++;
            if (last is not null) alive++;
        }
        return tested == 0 ? null : (double)alive / tested;
    }
}
