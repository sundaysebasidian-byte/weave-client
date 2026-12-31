using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Path = Microsoft.UI.Xaml.Shapes.Path;

namespace Weave.Windows;

/// <summary>Threads from the default exit down to the three columns of the routing page, one more for every rule.</summary>
public sealed class RouteStrands : UserControl
{
    private readonly Canvas _canvas = new();
    private (int Count, Brush Brush)[] _columns = Array.Empty<(int, Brush)>();

    public RouteStrands()
    {
        IsTabStop = false;
        IsHitTestVisible = false;
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetAccessibilityView(this, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);
        Content = _canvas;
        SizeChanged += (_, _) => Draw();
    }

    /// <summary>The space between the columns below, so the threads meet their middles.</summary>
    public double ColumnSpacing { get; set; }

    internal void Show(params (int Count, Brush Brush)[] columns) { _columns = columns; Draw(); }

    private void Draw()
    {
        _canvas.Children.Clear();
        double width = ActualWidth, height = ActualHeight;
        if (width <= 0 || height <= 0 || _columns.Length == 0) return;
        var column = (width - ColumnSpacing * (_columns.Length - 1)) / _columns.Length;
        for (var i = 0; i < _columns.Length; i++)
        {
            var threads = Math.Min(_columns[i].Count, 5) + 2;
            var geometry = new PathGeometry();
            for (var j = 0; j < threads; j++)
            {
                var place = j - (threads - 1) / 2.0;
                var end = i * (column + ColumnSpacing) + column / 2 + place * 20;
                var start = width / 2 + (i - (_columns.Length - 1) / 2.0) * 13 + place * 2.2;
                var figure = new PathFigure { StartPoint = new(start, 0), IsFilled = false };
                figure.Segments.Add(new BezierSegment { Point1 = new(start, height * 0.72), Point2 = new(end, height * 0.31), Point3 = new(end, height) });
                geometry.Figures.Add(figure);
            }
            _canvas.Children.Add(new Path { Data = geometry, Stroke = _columns[i].Brush, StrokeThickness = 1.4, Opacity = 0.75 });
        }
    }
}
