using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;
using WinPoint = global::Windows.Foundation.Point;

namespace Weave.Windows;

public sealed partial class TrafficChart : UserControl
{
    private const double Top = 16, Bottom = 12;
    private TrafficSeries? _series;
    private bool _active;
    private CurveBuffer? _download, _area, _upload;
    private (TrafficSeries? Series, long Revision, double Width, double Height)? _drawn;

    public TrafficChart() => InitializeComponent();

    /// <summary>Redraws from the series. Hover uses the period that each sample actually represented.</summary>
    public void SetData(TrafficSeries series, double seconds, bool active)
    {
        _series = series; _active = active;
        Redraw();
    }

    private void Host_SizeChanged(object sender, SizeChangedEventArgs e) => Redraw();

    private void Redraw()
    {
        double w = Host.ActualWidth, h = Host.ActualHeight;
        if (w <= 0 || h <= 0) return;
        var series = _active && _series is { Count: >= 2 } ? _series : null;
        var key = (series, series?.Revision ?? 0, w, h);
        if (_drawn == key) return; // Both the fill and the stroke survive unchanged status refreshes.
        _drawn = key;
        var baseline = h - Bottom;
        Place(GuideTop, Top, w); Place(GuideMid, Top + (baseline - Top) * 0.5, w); Place(GuideBase, baseline, w);
        Cursor.Height = h;
        if (series is null)
        {
            _download = _area = _upload = null;
            DownLine.Data = Line(new WinPoint(0, baseline), new WinPoint(w, baseline));
            DownLine.Opacity = 0.3;
            Area.Data = null; UpLine.Data = null; Head.Opacity = 0; Cursor.Opacity = 0; Tip.Opacity = 0;
            return;
        }
        DownLine.Opacity = 1;
        var down = ChartMath.Layout(series.NormalizedDown(), series.Capacity, w, h, Top, Bottom);
        var up = ChartMath.Layout(series.NormalizedUp(), series.Capacity, w, h, Top, Bottom);
        var downCurve = ChartMath.Smooth(down);
        DownLine.Data = Curve(ref _download, down, downCurve, false, h);
        Area.Data = Curve(ref _area, down, downCurve, true, h);
        UpLine.Data = Curve(ref _upload, up, ChartMath.Smooth(up), false, h);
        Head.Opacity = 1;
        Canvas.SetLeft(Head, down[^1].X - 4.5); Canvas.SetTop(Head, down[^1].Y - 4.5);
    }

    private static void Place(Microsoft.UI.Xaml.Shapes.Line line, double y, double width) { line.X1 = 0; line.X2 = width; line.Y1 = line.Y2 = y; }

    private static Geometry Line(WinPoint a, WinPoint b)
    {
        var figure = new PathFigure { StartPoint = a };
        figure.Segments.Add(new LineSegment { Point = b });
        var geometry = new PathGeometry();
        geometry.Figures.Add(figure);
        return geometry;
    }

    // Each of the 3 paths owns its segments. Reuse only within that path; XAML objects cannot have two parents.
    private sealed class CurveBuffer(int count, bool area)
    {
        private readonly PathFigure _figure = new() { IsClosed = area };
        private readonly BezierSegment[] _segments = new BezierSegment[count];
        private readonly LineSegment? _end = area ? new() : null, _start = area ? new() : null;
        private readonly PathGeometry _geometry = new();
        private bool _initialized;
        public int Count => _segments.Length;

        public Geometry Write(ChartMath.Pt[] points, ChartMath.Cubic[] cubics, double height)
        {
            if (!_initialized)
            {
                for (var i = 0; i < _segments.Length; i++) _figure.Segments.Add(_segments[i] = new());
                if (_end is not null && _start is not null) { _figure.Segments.Add(_end); _figure.Segments.Add(_start); }
                _geometry.Figures.Add(_figure);
                _initialized = true;
            }
            _figure.StartPoint = new(points[0].X, points[0].Y);
            for (var i = 0; i < _segments.Length; i++)
            {
                var c = cubics[i]; var s = _segments[i];
                s.Point1 = new(c.Control1.X, c.Control1.Y); s.Point2 = new(c.Control2.X, c.Control2.Y); s.Point3 = new(c.End.X, c.End.Y);
            }
            if (_end is not null && _start is not null) { _end.Point = new(points[^1].X, height); _start.Point = new(points[0].X, height); }
            return _geometry;
        }
    }

    private static Geometry Curve(ref CurveBuffer? buffer, ChartMath.Pt[] points, ChartMath.Cubic[] cubics, bool area, double height)
    {
        if (buffer is null || buffer.Count != cubics.Length) buffer = new(cubics.Length, area);
        return buffer.Write(points, cubics, height);
    }

    private void Host_PointerMoved(object sender, PointerRoutedEventArgs e)
    {
        var series = _series;
        if (!_active || series is null || series.Count < 2 || Host.ActualWidth <= 0) { Host_PointerExited(sender, e); return; }
        var x = e.GetCurrentPoint(Host).Position.X;
        var offset = series.Capacity - series.Count;
        var index = (int)Math.Round(x / Host.ActualWidth * (series.Capacity - 1)) - offset;
        if (index < 0 || index >= series.Count) { Host_PointerExited(sender, e); return; }
        var cursorX = (index + offset) * Host.ActualWidth / (series.Capacity - 1);
        Canvas.SetLeft(Cursor, cursorX);
        Cursor.Opacity = 0.35;
        var ago = series.SecondsAgo(index);
        TipText.Text = $"{(ago < 1 ? "now" : "−" + ago.ToString("F0", System.Globalization.CultureInfo.InvariantCulture) + " s")}   ↓ {RateFormat.Format(series.DownAt(index))}   ↑ {RateFormat.Format(series.UpAt(index))}";
        Tip.Measure(new global::Windows.Foundation.Size(double.PositiveInfinity, double.PositiveInfinity));
        Tip.Margin = new Thickness(Math.Clamp(cursorX + 12, 0, Math.Max(0, Host.ActualWidth - Tip.DesiredSize.Width)), 0, 0, 0);
        Tip.Opacity = 1;
    }

    private void Host_PointerExited(object sender, PointerRoutedEventArgs e) { Cursor.Opacity = 0; Tip.Opacity = 0; }
}
