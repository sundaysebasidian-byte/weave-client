using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Weave.Windows.Core;
using WinColor = global::Windows.UI.Color;

namespace Weave.Windows;

/// <summary>
/// The painted themes, laid out as on macOS: the whole painting behind the home page, a strip of it behind the other pages' title.
/// Only what rests directly on the painting takes its ink; cards and controls keep the palette's colours.
/// </summary>
public sealed partial class MainWindow
{
    private (int Theme, bool Dark, bool Home, double Width, double Height, double Header)? _paintingShown;
    private (string File, int Width)? _paintingDecoded;

    private MonetArt? Painting => Appearance.Themes[_appearance.Theme].Art;

    private void InitializePainting()
    {
        RootGrid.SizeChanged += (_, _) => UpdatePainting();
        PageHeader.SizeChanged += (_, _) => UpdatePainting();
    }

    /// <summary>Cheap to call often: nothing happens until the theme, mode, page or size changes.</summary>
    private void UpdatePainting()
    {
        if (!_initialized || _closed) return;
        var art = Painting;
        // The decoded canvas is about ten megabytes, so a window nobody can see does not keep it.
        var hidden = _hiddenToTray || _minimized;
        var painted = art is not null && !hidden;
        var width = painted ? RootGrid.ActualWidth : 0;
        var height = painted ? RootGrid.ActualHeight : 0;
        if (painted && (width <= 0 || height <= 0)) return;
        var home = _page == "0";
        var header = painted && !home ? AppTitleBar.ActualHeight + PageHeader.ActualHeight : 0;
        var shown = (_appearance.Theme, _appearanceDark, painted && home, width, height, header);
        if (_paintingShown == shown) return;
        _paintingShown = shown;
        if (art is null || hidden)
        {
            PaintingImage.Source = null;
            _paintingDecoded = null;
            PaintingLayer.Visibility = Visibility.Collapsed;
            if (art is null) InkOnPainting(null);
            return;
        }

        // The strip fades out a little below the title, so the page content rests on the plain canvas.
        var layer = home ? height : Math.Min(height, header + 34);
        var scale = home ? Math.Max(width / MonetArt.CanvasWidth, height / MonetArt.CanvasHeight)
            : Math.Max(width / MonetArt.CanvasWidth, layer / MonetArt.CanvasHeight);
        var imageWidth = MonetArt.CanvasWidth * scale;
        var imageHeight = MonetArt.CanvasHeight * scale;
        LoadPainting(art, imageWidth);
        PaintingImage.Width = imageWidth;
        PaintingImage.Height = imageHeight;
        Canvas.SetLeft(PaintingImage, (width - imageWidth) / 2);
        Canvas.SetTop(PaintingImage, home ? 0 : -Math.Min(imageHeight * art.HeaderTop, imageHeight - layer));
        foreach (var cover in new FrameworkElement[] { PaintingNight, PaintingGlaze, PaintingFade })
        {
            cover.Width = width;
            cover.Height = layer;
        }
        PaintingLayer.Clip = new RectangleGeometry { Rect = new(0, 0, width, layer) };

        var dark = _appearanceDark;
        PaintingNight.Opacity = dark ? MonetArt.NightShade : 0;
        var glaze = art.Glaze(dark);
        var shade = art.Shade(dark, home);
        PaintingGlaze.Fill = home
            // Only the top, where the status is, needs the wash; the rest keeps its colours.
            ? Vertical(glaze, (0, shade), (0.26, shade), (0.5, shade * 0.65), (0.7, 0))
            : Vertical(glaze, (0, shade), (1, shade));
        PaintingFade.Fill = home ? null
            : Vertical(Appearance.Themes[_appearance.Theme].For(dark).Base, (0.62, 0), (0.72, 0.16), (0.88, 0.84), (1, 1));
        PaintingLayer.Visibility = Visibility.Visible;
        InkOnPainting(art);
    }

    private void LoadPainting(MonetArt art, double shownWidth)
    {
        var pixels = shownWidth * (RootGrid.XamlRoot?.RasterizationScale ?? 1);
        // In steps, so dragging the window edge does not decode on every frame; never beyond the canvas itself.
        var decode = (int)Math.Min(MonetArt.CanvasWidth, Math.Ceiling(pixels / 256) * 256);
        if (_paintingDecoded is { } held && held.File == art.File && held.Width >= decode) return;
        _paintingDecoded = (art.File, decode);
        PaintingImage.Source = new BitmapImage
        {
            DecodePixelWidth = decode,
            UriSource = new Uri(Path.Combine(AppContext.BaseDirectory, "Assets", "paintings", art.File)),
        };
    }

    private static LinearGradientBrush Vertical(string hex, params (double At, double Opacity)[] stops)
    {
        var brush = new LinearGradientBrush { StartPoint = new(0, 0), EndPoint = new(0, 1) };
        foreach (var (at, opacity) in stops) brush.GradientStops.Add(new GradientStop { Color = Rgb(hex, opacity), Offset = at });
        return brush;
    }

    private void InkOnPainting(MonetArt? art)
    {
        var colors = CurrentColors;
        var painted = art is not null;
        var ink = painted ? new SolidColorBrush(Rgb(art!.Ink(_appearanceDark))) : null;
        // Titles and numbers take their colour from a style, so clearing the local value restores it.
        foreach (var text in new[] { HeroState, PageTitle, SessionValue })
            if (ink is null) text.ClearValue(TextBlock.ForegroundProperty);
            else text.Foreground = ink;
        UptimeValue.Foreground = HomeDetail.Foreground = ink ?? ThemeBrush("WeaveMutedBrush");
        SessionUnit.Foreground = ink ?? ThemeBrush("WeaveMutedBrush");
        HomeWarning.Foreground = ink ?? ThemeBrush("WeaveCautionBrush");
        SessionRingOutline.Stroke = ink ?? ThemeBrush("WeaveAccentBrush");
        HomeMetricsCard.Opacity = painted ? 1 : 0;
        ApplyStrandColors();
        if (ink is not null) ApplyCaptionColors(ink.Color, ink.Color);
        else ApplyCaptionColors(Rgb(colors.Ink), Rgb(colors.Muted));
    }

    private void ApplyStrandColors()
    {
        var c = CurrentColors;
        if (Painting is { } art)
        {
            var ink = Rgb(art.Ink(_appearanceDark));
            // No canvas-coloured cut at the crossing: it would show as a patch on the painting.
            Strand.SetColors(new(ink, ink, WinColor.FromArgb(0, 0, 0, 0), Rgb(art.Glint), Rgb(c.Caution)));
        }
        else Strand.SetColors(new(Rgb(c.Accent), Rgb(c.Ink), Rgb(c.Base), Rgb(c.Success), Rgb(c.Caution)));
        EvidenceStrand.SetColors(new(Rgb(c.Accent), Rgb(c.Ink), Rgb(c.Base), Rgb(c.Success), Rgb(c.Caution)));
    }
}
