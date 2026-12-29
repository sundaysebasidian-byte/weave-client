using System.ComponentModel;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>A single live resource for XAML; updates without replacing the window or proxy session.</summary>
public sealed partial class UiText : INotifyPropertyChanged
{
    public UiText() => L.Changed += (_, _) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(null));
    public event PropertyChangedEventHandler? PropertyChanged;

    // Root-level shortcuts remain global, but their discovery belongs to
    // the matching navigation control, not arbitrary window background hover.
    public string NavOverviewShortcut => $"{NavOverview} (Ctrl+1)";
    public string RoutingShortcut => $"{Routing} (Ctrl+2)";
    public string SubscriptionsShortcut => $"{Subscriptions} (Ctrl+3)";
    public string SettingsShortcut => $"{Settings} (Ctrl+4)";
    public string NetworkPrivacyShortcut => $"{NetworkPrivacy} (Ctrl+5)";
    public string DeviceSyncShortcut => $"{DeviceSync} (Ctrl+6)";
}
