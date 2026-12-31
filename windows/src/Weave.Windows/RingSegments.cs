using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Path = Microsoft.UI.Xaml.Shapes.Path;
using WinPoint = global::Windows.Foundation.Point;

namespace Weave.Windows;

/// <summary>A ring with one arc for each check, in the colour of its result.</summary>
public sealed class RingSegments : UserControl
{
    private const double Size = 220, Thickness = 9;
    private readonly Canvas _canvas = new() { Width = Size, Height = Size };

    public RingSegments()
    {
        Width = Height = Size;
        IsTabStop = false;
        IsHitTestVisible = false;
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetAccessibilityView(this, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);
        Content = _canvas;
    }

    internal void Show(IReadOnlyList<Brush> segments, Brush rest)
    {
        _canvas.Children.Clear();
        if (segments.Count < 2)
        {
            _canvas.Children.Add(new Ellipse { Width = Size, Height = Size, StrokeThickness = Thickness, Stroke = segments.Count == 1 ? segments[0] : rest });
            return;
        }
        // Round caps reach half a stroke past each end, so the gap is counted from their edges.
        const double radius = (Size - Thickness) / 2;
        var gap = (Thickness + 6) / radius;
        var step = 2 * Math.PI / segments.Count;
        for (var i = 0; i < segments.Count; i++)
        {
            double from = i * step + gap / 2, to = (i + 1) * step - gap / 2;
            WinPoint At(double angle) => new(Size / 2 + radius * Math.Sin(angle), Size / 2 - radius * Math.Cos(angle));
            var figure = new PathFigure { StartPoint = At(from), IsFilled = false };
            figure.Segments.Add(new ArcSegment { Point = At(to), Size = new(radius, radius), SweepDirection = SweepDirection.Clockwise, IsLargeArc = to - from > Math.PI });
            var geometry = new PathGeometry();
            geometry.Figures.Add(figure);
            _canvas.Children.Add(new Path { Data = geometry, Stroke = segments[i], StrokeThickness = Thickness, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round });
        }
    }
}
