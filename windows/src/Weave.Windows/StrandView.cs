using System.Diagnostics;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Path = Microsoft.UI.Xaml.Shapes.Path;
using Weave.Windows.Core;
using WinColor = global::Windows.UI.Color;
using WinPoint = global::Windows.Foundation.Point;

namespace Weave.Windows;

internal enum StrandState { Idle, Weaving, Connected, Unconfirmed }

internal readonly record struct StrandColors(WinColor Thread, WinColor Ink, WinColor Canvas, WinColor Good, WinColor Caution);

/// <summary>
/// Draws <see cref="StrandGeometry"/>. The thread lies loose at rest, is written and tied while connecting, and carries a green light
/// once connected. It only redraws while something changes: a settled thread costs nothing.
/// </summary>
public sealed class StrandView : UserControl
{
    private const double LightAtRest = 0.77, LightReach = 0.075;
    private static readonly (double Side, double Opacity, double Phase)[] Companions = { (-1, 0.46, 0), (1, 0.34, 1.7), (-1.9, 0.2, 3.1) };

    private readonly Path _warp = new(), _thread = new(), _gap = new(), _over = new(), _light = new();
    private readonly Path[] _companions = Companions.Select(_ => new Path { StrokeThickness = 0.6 }).ToArray();
    private readonly Stopwatch _clock = new();
    private DispatcherQueueTimer? _timer;
    private StrandState _state = StrandState.Idle;
    private double _tension, _fromTension, _reveal = 1;
    private bool _visible = true, _drawnSettled;
    private const double WrittenAfter = 1.8; // tension and reveal have both reached their targets

    public StrandView()
    {
        IsTabStop = false;
        IsHitTestVisible = false;
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetAccessibilityView(this, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);
        var canvas = new Canvas();
        canvas.Children.Add(_warp);
        foreach (var companion in _companions) canvas.Children.Add(companion);
        foreach (var path in new[] { _thread, _gap, _over, _light }) canvas.Children.Add(path);
        Content = canvas;
        SizeChanged += (_, _) => { DrawWarp(); Draw(); };
        Unloaded += (_, _) => StopMotion();
    }

    internal void SetColors(StrandColors colors)
    {
        _thread.Fill = _over.Fill = new SolidColorBrush(colors.Thread);
        _gap.Fill = new SolidColorBrush(colors.Canvas);
        _warp.Fill = Fade(colors.Ink, 0.035, 0.3, vertical: true);
        for (var i = 0; i < _companions.Length; i++) _companions[i].Stroke = Fade(colors.Thread, Companions[i].Opacity, 0.18);
        _good = Fade(colors.Good, 0.8, 0.5);
        _caution = new SolidColorBrush(colors.Caution);
        Draw();
    }

    private Brush? _good, _caution;

    private static LinearGradientBrush Fade(WinColor color, double opacity, double edge, bool vertical = false)
    {
        color.A = (byte)Math.Round(255 * opacity);
        var clear = color; clear.A = 0;
        var brush = new LinearGradientBrush { StartPoint = new(0, 0), EndPoint = vertical ? new(0, 1) : new(1, 0) };
        foreach (var (at, stop) in new[] { (0, clear), (edge, color), (1 - edge, color), (1.0, clear) })
            brush.GradientStops.Add(new GradientStop { Color = stop, Offset = at });
        return brush;
    }

    /// <summary>Moves to a state; without <paramref name="animate"/>, or with animations off in Windows, it is drawn settled at once.</summary>
    internal void Show(StrandState state, bool animate = true)
    {
        var writing = state == StrandState.Weaving && _state is StrandState.Idle;
        _state = state;
        _fromTension = _tension;
        _reveal = writing ? 0 : 1;
        if (!animate || !_visible || !PageMotion.AnimationsAllowed || ActualWidth <= 0) { Settle(); return; }
        _clock.Restart();
        _drawnSettled = false;
        StartMotion();
    }

    internal void SetPresentationVisible(bool visible)
    {
        if (_visible == visible) return;
        _visible = visible;
        if (!visible) { Settle(); return; }
        Draw();
        if (_state == StrandState.Weaving && PageMotion.AnimationsAllowed) { _clock.Restart(); _drawnSettled = false; StartMotion(); }
    }

    internal void Settle()
    {
        StopMotion();
        _tension = _fromTension = TargetTension;
        _reveal = 1;
        Draw();
    }

    private double TargetTension => _state switch { StrandState.Idle => 0, StrandState.Weaving => 0.78, _ => 1 };

    private void StartMotion()
    {
        if (_timer is null)
        {
            _timer = DispatcherQueue.CreateTimer();
            _timer.Interval = TimeSpan.FromMilliseconds(16);
            _timer.Tick += (_, _) => Advance();
        }
        _timer.Start();
    }

    private void StopMotion() => _timer?.Stop();

    private static double Ease(double seconds, double over) { var t = Math.Clamp(seconds / over, 0, 1); return t * t * (3 - 2 * t); }

    private void Advance()
    {
        var seconds = _clock.Elapsed.TotalSeconds;
        _tension = _fromTension + (TargetTension - _fromTension) * Ease(seconds, _state == StrandState.Idle ? 0.9 : 1.4);
        if (_state == StrandState.Weaving) _reveal = Math.Max(_reveal, Ease(seconds, 1.7));
        // Connecting keeps a light running along the thread; every other state comes to rest.
        if (_state != StrandState.Weaving && seconds >= 2.4) { Settle(); return; }
        // Once written and drawn tight, only the running light moves: rebuilding the thread itself on every
        // frame of a slow connection was most of the UI thread's work.
        if (_state == StrandState.Weaving && seconds > WrittenAfter && _drawnSettled) DrawLight(Geometry());
        else { Draw(); _drawnSettled = seconds > WrittenAfter; }
    }

    private double? LightCentre()
    {
        var moving = _timer?.IsRunning == true;
        var seconds = _clock.Elapsed.TotalSeconds;
        return _state switch
        {
            StrandState.Connected => moving ? -LightReach + (LightAtRest + LightReach) * Ease(seconds, 2.4) : LightAtRest,
            StrandState.Weaving when moving && seconds > 1.7 => (seconds - 1.7) * 0.55 % (1 + 4 * LightReach) - LightReach,
            _ => null,
        };
    }

    private StrandGeometry? Geometry() =>
        ActualWidth > 0 && ActualHeight > 0 ? new StrandGeometry(ActualWidth, ActualHeight, _tension, _reveal) : null;

    private void Draw()
    {
        if (Geometry() is not { } geometry) return;
        for (var i = 0; i < _companions.Length; i++)
        {
            var (before, after) = geometry.Companion(Companions[i].Side, Companions[i].Phase);
            _companions[i].Data = Shape(false, before, after);
        }
        _thread.Data = Shape(true, geometry.Outline(0, 1));
        if (geometry.Crossing() is { } crossing)
        {
            _gap.Data = Shape(true, geometry.Outline(crossing - 0.011, crossing + 0.011, 1.4));
            _over.Data = Shape(true, geometry.Outline(crossing - 0.024, crossing + 0.024));
        }
        else _gap.Data = _over.Data = null;
        DrawLight(geometry);
    }

    private void DrawLight(StrandGeometry? drawn)
    {
        if (drawn is not { } geometry) return;
        if (_state == StrandState.Unconfirmed)
        {
            _light.Fill = _caution;
            _light.Data = Shape(true, geometry.Outline(0.5 + geometry.LoopWindow / 2, 1, 0.1));
        }
        else
        {
            _light.Fill = _good;
            _light.Data = LightCentre() is { } centre ? Shape(true, geometry.Outline(centre - LightReach, centre + LightReach, 0.35)) : null;
        }
    }

    private void DrawWarp()
    {
        var lines = new GeometryGroup();
        for (var x = 9.0; x < ActualWidth; x += 18) lines.Children.Add(new RectangleGeometry { Rect = new(x, 0, 1, ActualHeight) });
        _warp.Data = lines;
    }

    private static Geometry? Shape(bool closed, params StrandPoint[][] figures)
    {
        PathGeometry? geometry = null;
        foreach (var points in figures)
        {
            if (points.Length < 2) continue;
            var line = new PolyLineSegment();
            for (var i = 1; i < points.Length; i++) line.Points.Add(new WinPoint(points[i].X, points[i].Y));
            var figure = new PathFigure { StartPoint = new WinPoint(points[0].X, points[0].Y), IsClosed = closed, IsFilled = closed };
            figure.Segments.Add(line);
            (geometry ??= new PathGeometry { FillRule = FillRule.Nonzero }).Figures.Add(figure);
        }
        return geometry;
    }
}
