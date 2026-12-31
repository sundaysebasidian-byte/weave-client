namespace Weave.Windows.Core;

public readonly record struct StrandPoint(double X, double Y);

/// <summary>
/// The home page's one stroke, as on Android (WeaveStrandGeometry.kt) and macOS (OneStroke.swift): a thread across the page that ties
/// a single loop at its middle once connected. Positions along the thread run from 0 to 1.
/// </summary>
/// <param name="tension">0 is a thread lying loose, 1 a tied loop.</param>
/// <param name="reveal">How much of the thread has been written, from the left.</param>
public readonly struct StrandGeometry(double width, double height, double tension, double reveal = 1)
{
    private const double FullWidth = 2.3, HairWidth = 0.25;

    private double Left => width * 0.06;
    private double Span => width * 0.88;
    private double Radius => MaxRadius * tension;
    private double MaxRadius => Math.Min(height * 0.24, 54);
    private double Visible => Math.Clamp(reveal, 0.02, 1);

    /// <summary>The part of the thread, around its middle, that the loop is tied in.</summary>
    public double LoopWindow => Math.Min(0.3, 2 * MaxRadius / Math.Max(1, Span));

    public StrandPoint At(double u)
    {
        var drift = 5 * (1 - 0.8 * tension);
        var x = Left + Span * u;
        var y = height / 2 + 0.62 * Radius + drift * Math.Sin(2 * Math.PI * 0.8 * u - 1) * Math.Sin(Math.PI * u);
        var q = (u - (0.5 - LoopWindow / 2)) / LoopWindow;
        if (Radius > 0 && q is > 0 and < 1)
        {
            x += Radius * Math.Sin(2 * Math.PI * q);
            y -= Radius * (1 - Math.Cos(2 * Math.PI * q)) * 0.7;
        }
        return new(x, y);
    }

    // A calligraphic taper: fine at both ends, full in the middle.
    private double HalfWidth(double u) =>
        (HairWidth + (FullWidth - HairWidth) * Math.Sqrt(Math.Max(0, Math.Sin(Math.PI * Math.Min(1, u / Visible))))) / 2;

    /// <summary>The thread between two positions as a filled outline, <paramref name="extra"/> wider on each side.</summary>
    public StrandPoint[] Outline(double from, double to, double extra = 0)
    {
        from = Math.Max(0, from); to = Math.Min(Visible, to);
        if (to <= from) return Array.Empty<StrandPoint>();
        var at = Positions(from, to);
        var outline = new StrandPoint[at.Count * 2];
        for (var i = 0; i < at.Count; i++)
        {
            var a = At(Math.Max(0, at[i] - 0.0004)); var b = At(Math.Min(1, at[i] + 0.0004));
            double dx = a.Y - b.Y, dy = b.X - a.X, length = Math.Max(1e-6, Math.Sqrt(dx * dx + dy * dy)), half = HalfWidth(at[i]) + extra;
            var p = At(at[i]);
            outline[i] = new(p.X + dx / length * half, p.Y + dy / length * half);
            outline[^(i + 1)] = new(p.X - dx / length * half, p.Y - dy / length * half);
        }
        return outline;
    }

    // The loop turns fast and needs far more points than the straight ends, or it shows as a polygon on a wide window.
    private List<double> Positions(double from, double to)
    {
        double start = 0.5 - LoopWindow / 2, end = 0.5 + LoopWindow / 2;
        var positions = new List<double>(256);
        for (var u = from; u < to;)
        {
            positions.Add(u);
            u += u >= start - 0.001 && u < end ? LoopWindow / 160 : 0.008;
            if (positions[^1] < start && u > start) u = start;
        }
        positions.Add(to);
        return positions;
    }

    /// <summary>A hairline beside the thread that gathers into it before the loop; one line for each side of the loop.</summary>
    public (StrandPoint[] Before, StrandPoint[] After) Companion(double side, double phase)
    {
        const int steps = 48;
        var limit = Visible;
        var edge = LoopWindow / 2;
        var self = this;
        StrandPoint[] Line(double from, double to)
        {
            if (to <= from) return Array.Empty<StrandPoint>();
            var line = new StrandPoint[steps + 1];
            for (var i = 0; i <= steps; i++)
            {
                var u = from + (to - from) * i / steps;
                var ease = Math.Min(1, Math.Max(0, Math.Abs(u - 0.5) - edge) / 0.25);
                var spread = 11 * ease * ease * (3 - 2 * ease) * limit * (1 + 0.35 * Math.Sin(2 * Math.PI * 1.3 * u + phase));
                var p = self.At(u);
                line[i] = new(p.X, p.Y + side * spread);
            }
            return line;
        }
        return (Line(0, Math.Min(limit, 0.5 - edge)), Line(0.5 + edge, limit));
    }

    /// <summary>Where the second pass of the loop goes over the first. Null while the loop is too small to cross itself.</summary>
    public double? Crossing()
    {
        double span = Span * LoopWindow, radius = Radius;
        double F(double q) => 2 * span * q + 2 * radius * Math.Sin(2 * Math.PI * q) - span;
        double low = 0, high = 0.4999;
        if (span <= 0 || radius * 2 * Math.PI <= span * 1.0001 || F(high) <= 0) return null;
        for (var i = 0; i < 28; i++)
        {
            var middle = (low + high) / 2;
            if (F(middle) < 0) low = middle; else high = middle;
        }
        var at = 0.5 - LoopWindow / 2 + LoopWindow * (1 - (low + high) / 2);
        return at < Visible ? at : null;
    }
}
