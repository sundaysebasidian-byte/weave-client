using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;
using Weave.Windows.Core;

namespace Weave.Windows;

// Color and mode travel together, so a switch rebuilds a gallery cell once
// instead of rendering an intermediate mix with the previous mode.
public sealed record ThemePreviewStyle(ThemeColors Colors, bool IsDark, MonetArt? Art = null);

/// <summary>A theme's card in the appearance gallery: its painting, or a miniature of the window in its own colours.</summary>
public sealed class ThemePreview : UserControl
{
    private const double W = 128, H = 66;
    public static readonly DependencyProperty PreviewProperty = DependencyProperty.Register(
        nameof(Preview), typeof(ThemePreviewStyle), typeof(ThemePreview), new PropertyMetadata(null, (d, _) => ((ThemePreview)d).Rebuild()));

    private readonly Canvas _canvas = new() { Width = W, Height = H };
    private readonly Border _ground;
    private readonly Viewbox _drawing;
    private static readonly Dictionary<string, BitmapImage> Thumbnails = new();

    public ThemePreview()
    {
        // The ground fills whatever width the cell has; the drawing on it keeps its proportions.
        _drawing = new Viewbox { Stretch = Stretch.Uniform, HorizontalAlignment = HorizontalAlignment.Left, Child = _canvas };
        _ground = new Border { CornerRadius = new CornerRadius(12), BorderThickness = new Thickness(1), Child = _drawing };
        Content = _ground;
        IsTabStop = false;
        IsHitTestVisible = false;
    }

    public ThemePreviewStyle? Preview { get => (ThemePreviewStyle?)GetValue(PreviewProperty); set => SetValue(PreviewProperty, value); }

    private static SolidColorBrush Solid(string hex)
    {
        var (r, g, b, _) = Appearance.ParseHex(hex);
        return new(global::Windows.UI.Color.FromArgb(255, r, g, b));
    }

    private void Box(double x, double y, double w, double h, double radius, string fill)
    {
        var box = new Rectangle { Width = w, Height = h, RadiusX = radius, RadiusY = radius, Fill = Solid(fill) };
        Canvas.SetLeft(box, x); Canvas.SetTop(box, y); _canvas.Children.Add(box);
    }

    private void Rebuild()
    {
        _canvas.Children.Clear();
        if (Preview is not { } preview) return;
        var (c, dark, art) = preview;
        _ground.BorderBrush = Solid(c.Surfaces(dark).Line);
        if (art is not null) { ShowPainting(art, dark); return; }
        _ground.Child = _drawing;
        _ground.Background = Solid(c.Base);
        Box(6, 6, 20, 52, 5, c.Card);
        Box(32, 7, 26, 6, 3, c.Accent);
        var thread = new PathFigure { StartPoint = new(32, 38) };
        thread.Segments.Add(new LineSegment { Point = new(54, 38) });
        thread.Segments.Add(new BezierSegment { Point1 = new(66, 38), Point2 = new(70, 25), Point3 = new(62, 25) });
        thread.Segments.Add(new BezierSegment { Point1 = new(54, 25), Point2 = new(58, 38), Point3 = new(70, 38) });
        thread.Segments.Add(new LineSegment { Point = new(92, 38) });
        var line = new PathGeometry();
        line.Figures.Add(thread);
        _canvas.Children.Add(new Microsoft.UI.Xaml.Shapes.Path { Data = line, Stroke = Solid(c.Accent), StrokeThickness = 1.5 });
        Box(32, 48, 60, 10, 5, c.Card);
    }

    private void ShowPainting(MonetArt art, bool dark)
    {
        if (!Thumbnails.TryGetValue(art.File, out var picture))
            Thumbnails[art.File] = picture = new BitmapImage
            {
                DecodePixelWidth = 320,
                UriSource = new Uri(System.IO.Path.Combine(AppContext.BaseDirectory, "Assets", "paintings", art.File)),
            };
        _ground.Background = new ImageBrush
        {
            ImageSource = picture, Stretch = Stretch.UniformToFill,
            AlignmentY = art.PreviewCentre > 0.56 ? AlignmentY.Bottom : AlignmentY.Center,
        };
        _ground.Child = dark ? new Border { CornerRadius = new CornerRadius(11), Background = Solid("000000"), Opacity = 0.28 } : null;
    }
}
