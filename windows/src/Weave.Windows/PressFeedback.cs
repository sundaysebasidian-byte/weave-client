using System.Numerics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;

namespace Weave.Windows;

/// <summary>A button gives way a little under the pointer, as on macOS (WeaveTapFeedback). Drawing only; the hit area stays.</summary>
public static class PressFeedback
{
    public static readonly DependencyProperty IsEnabledProperty =
        DependencyProperty.RegisterAttached("IsEnabled", typeof(bool), typeof(PressFeedback), new PropertyMetadata(false, Changed));

    public static bool GetIsEnabled(DependencyObject target) => (bool)target.GetValue(IsEnabledProperty);
    public static void SetIsEnabled(DependencyObject target, bool value) => target.SetValue(IsEnabledProperty, value);

    private static readonly PointerEventHandler Down = (sender, _) => Press(sender, true);
    private static readonly PointerEventHandler Up = (sender, _) => Press(sender, false);

    private static void Changed(DependencyObject target, DependencyPropertyChangedEventArgs args)
    {
        if (target is not Control control) return;
        var released = new[] { UIElement.PointerReleasedEvent, UIElement.PointerCanceledEvent, UIElement.PointerCaptureLostEvent, UIElement.PointerExitedEvent };
        control.RemoveHandler(UIElement.PointerPressedEvent, Down);
        foreach (var routed in released) control.RemoveHandler(routed, Up);
        if (args.NewValue is not true) return;
        // Buttons mark pointer events handled, so they have to be asked for explicitly.
        control.AddHandler(UIElement.PointerPressedEvent, Down, true);
        foreach (var routed in released) control.AddHandler(routed, Up, true);
    }

    private static void Press(object sender, bool down)
    {
        if (sender is not Control control || (down && (!control.IsEnabled || !PageMotion.AnimationsAllowed))) return;
        if (!down && control.Scale == Vector3.One) return;
        control.CenterPoint = new Vector3((float)control.ActualWidth / 2, (float)control.ActualHeight / 2, 0);
        control.ScaleTransition ??= new Vector3Transition { Duration = TimeSpan.FromMilliseconds(120) };
        control.Scale = down ? new Vector3(0.97f, 0.97f, 1) : Vector3.One;
    }
}
