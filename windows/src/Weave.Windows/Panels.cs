using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using global::Windows.Foundation;

namespace Weave.Windows;

/// <summary>Equal cells in two columns, or in one when a column would drop under <see cref="MinColumnWidth"/>.</summary>
public sealed class TwoColumnPanel : Panel
{
    public double Spacing { get; set; } = 8;
    public double MinColumnWidth { get; set; } = 200;

    private int Columns(double width) => double.IsInfinity(width) || (width - Spacing) / 2 >= MinColumnWidth ? 2 : 1;
    private double CellWidth(double width) => Columns(width) == 2 ? Math.Floor((width - Spacing) / 2) : width;
    private List<UIElement> Shown() => Children.Where(child => child.Visibility == Visibility.Visible).ToList();

    protected override Size MeasureOverride(Size availableSize)
    {
        var width = double.IsInfinity(availableSize.Width) ? MinColumnWidth * 2 + Spacing : availableSize.Width;
        var children = Shown();
        foreach (var child in children) child.Measure(new Size(CellWidth(width), double.PositiveInfinity));
        double height = 0;
        foreach (var row in children.Chunk(Columns(width))) height += row.Max(child => child.DesiredSize.Height) + Spacing;
        return new Size(width, Math.Max(0, height - Spacing));
    }

    protected override Size ArrangeOverride(Size finalSize)
    {
        double y = 0, cell = CellWidth(finalSize.Width);
        foreach (var row in Shown().Chunk(Columns(finalSize.Width)))
        {
            var height = row.Max(child => child.DesiredSize.Height);
            for (var i = 0; i < row.Length; i++) row[i].Arrange(new Rect(i * (cell + Spacing), y, cell, height));
            y += height + Spacing;
        }
        return finalSize;
    }
}

/// <summary>
/// A row whose last child, its actions, shows only under the pointer or with focus. It keeps its place and stays in the accessibility
/// tree; once the row has been touched it stays visible, because there is no hovering with a finger.
/// </summary>
public sealed class RevealPanel : Grid
{
    private bool _over, _focused, _touched;

    public RevealPanel()
    {
        PointerEntered += (_, e) => { _over = true; _touched |= e.Pointer.PointerDeviceType != Microsoft.UI.Input.PointerDeviceType.Mouse; Update(); };
        PointerExited += (_, _) => { _over = false; Update(); };
        PointerCanceled += (_, _) => { _over = false; Update(); };
        PointerCaptureLost += (_, _) => Update();
        GotFocus += (_, _) => { _focused = true; Update(); };
        LostFocus += (_, _) => { _focused = false; Update(); };
        Loaded += (_, _) => { _over = false; Update(); };
    }

    private void Update()
    {
        if (Children.Count > 0) Children[^1].Opacity = _over || _focused || _touched ? 1 : 0;
    }
}
