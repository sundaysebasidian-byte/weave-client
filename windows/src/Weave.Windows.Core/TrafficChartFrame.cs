namespace Weave.Windows.Core;

/// <summary>One UI-owned scratch frame. All points belong to the current series revision.
/// The renderer consumes the spans synchronously; no stale geometry or shared XAML object.</summary>
internal sealed class TrafficChartFrame
{
    private ChartMath.Pt[] _down = [], _up = [];
    private ChartMath.Cubic[] _downCurves = [], _upCurves = [];
    private int _count;
    internal ReadOnlySpan<ChartMath.Pt> Down => _down.AsSpan(0, _count);
    internal ReadOnlySpan<ChartMath.Pt> Up => _up.AsSpan(0, _count);
    internal ReadOnlySpan<ChartMath.Cubic> DownCurves => _downCurves.AsSpan(0, Math.Max(0, _count - 1));
    internal ReadOnlySpan<ChartMath.Cubic> UpCurves => _upCurves.AsSpan(0, Math.Max(0, _count - 1));

    internal void Update(TrafficSeries series, double width, double height, double top, double bottom)
    {
        int count = series.Count;
        // The count only grows while the bounded ring fills. A new shorter
        // series uses a slice; none of the preceding frame's tail is published.
        if (_down.Length < count)
        {
            int capacity = series.Capacity;
            _down = new ChartMath.Pt[capacity]; _up = new ChartMath.Pt[capacity];
            _downCurves = new ChartMath.Cubic[Math.Max(0, capacity - 1)];
            _upCurves = new ChartMath.Cubic[Math.Max(0, capacity - 1)];
        }
        _count = count;
        double scale = series.ScaleMax(); // exact shared scale of the original two independent normalizations
        int offset = series.Capacity - count;
        for (int i = 0; i < count; i++)
        {
            double x = (i + offset) * width / Math.Max(1, series.Capacity - 1);
            _down[i] = new(x, height - bottom - Math.Clamp(series.DownAt(i) / scale, 0, 1) * (height - top - bottom));
            _up[i] = new(x, height - bottom - Math.Clamp(series.UpAt(i) / scale, 0, 1) * (height - top - bottom));
        }
        WriteCurves(Down, _downCurves);
        WriteCurves(Up, _upCurves);
    }

    private static void WriteCurves(ReadOnlySpan<ChartMath.Pt> p, Span<ChartMath.Cubic> output)
    {
        for (int i = 0; i < p.Length - 1; i++)
        {
            var p0 = p[Math.Max(0, i - 1)]; var p1 = p[i];
            var p2 = p[i + 1]; var p3 = p[Math.Min(p.Length - 1, i + 2)];
            output[i] = new(new(p1.X + (p2.X - p0.X) / 6, p1.Y + (p2.Y - p0.Y) / 6),
                new(p2.X - (p3.X - p1.X) / 6, p2.Y - (p3.Y - p1.Y) / 6), p2);
        }
    }
}
