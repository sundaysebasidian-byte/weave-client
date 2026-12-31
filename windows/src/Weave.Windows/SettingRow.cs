using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Weave.Windows;

/// <summary>One setting on its own card: icon, name, and the control given as content. The template is in App.xaml.</summary>
public sealed class SettingRow : ContentControl
{
    public static readonly DependencyProperty IconProperty = DependencyProperty.Register(
        nameof(Icon), typeof(string), typeof(SettingRow), new PropertyMetadata(""));
    public static readonly DependencyProperty HeaderProperty = DependencyProperty.Register(
        nameof(Header), typeof(string), typeof(SettingRow), new PropertyMetadata(""));

    public string Icon { get => (string)GetValue(IconProperty); set => SetValue(IconProperty, value); }
    public string Header { get => (string)GetValue(HeaderProperty); set => SetValue(HeaderProperty, value); }
}

/// <summary>The same card as a button: icon, name, an optional short detail and a chevron.</summary>
public sealed class LinkRow : Button
{
    public static readonly DependencyProperty IconProperty = DependencyProperty.Register(
        nameof(Icon), typeof(string), typeof(LinkRow), new PropertyMetadata(""));
    public static readonly DependencyProperty DetailProperty = DependencyProperty.Register(
        nameof(Detail), typeof(string), typeof(LinkRow), new PropertyMetadata(""));

    public string Icon { get => (string)GetValue(IconProperty); set => SetValue(IconProperty, value); }
    public string Detail { get => (string)GetValue(DetailProperty); set => SetValue(DetailProperty, value); }
}

/// <summary>Content opened by a button elsewhere on the page.</summary>
public sealed class CollapsibleSection : ContentControl
{
    public static readonly DependencyProperty IsExpandedProperty = DependencyProperty.Register(
        nameof(IsExpanded), typeof(bool), typeof(CollapsibleSection),
        new PropertyMetadata(false, (d, e) => ((CollapsibleSection)d).Visibility = (bool)e.NewValue ? Visibility.Visible : Visibility.Collapsed));

    public CollapsibleSection() => Visibility = Visibility.Collapsed;

    public bool IsExpanded { get => (bool)GetValue(IsExpandedProperty); set => SetValue(IsExpandedProperty, value); }
}
