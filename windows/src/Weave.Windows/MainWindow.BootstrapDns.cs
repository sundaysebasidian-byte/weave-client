using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private DnsBootstrapProfile _bootstrapProfile;
    private string _bootstrapEndpoint = "";

    private async void EditBootstrapDns_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _busy || !_dataLoaded || !_model.LibraryViewUsable || RootGrid.XamlRoot is null) return;
        await RunCancellableAsync(async token =>
        {
            var initial = (_bootstrapProfile, _bootstrapEndpoint);
            var profiles = Enum.GetValues<DnsBootstrapProfile>();
            var dropdown = new ComboBox { ItemsSource = profiles.Select(p => L.T(DnsBootstrap.LabelKey(p))).ToArray(),
                SelectedIndex = Array.IndexOf(profiles, _bootstrapProfile), HorizontalAlignment = HorizontalAlignment.Stretch };
            var custom = new TextBox { Text = _bootstrapEndpoint, Header = L.T("公网 IP 加密 DNS"),
                PlaceholderText = "https://1.1.1.1/dns-query" };
            var note = new TextBlock { Text = L.T("仅用于确定代理节点和 DNS 服务器地址，与普通网站 DNS 分开。不会自动退回明文或系统 DNS。"),
                TextWrapping = TextWrapping.Wrap };
            var validation = new TextBlock { TextWrapping = TextWrapping.Wrap };
            var panel = new StackPanel { Spacing=12 };
            panel.Children.Add(note); panel.Children.Add(dropdown); panel.Children.Add(custom); panel.Children.Add(validation);
            var dialog = new ContentDialog { Title=L.T("节点解析"), Content=panel, CloseButtonText=L.T("取消"),
                PrimaryButtonText=L.T("保存"), DefaultButton=ContentDialogButton.Close, XamlRoot=RootGrid.XamlRoot,
                RequestedTheme=RootGrid.ActualTheme };
            void Validate()
            {
                bool selected = dropdown.SelectedIndex >= 0 && dropdown.SelectedIndex < profiles.Length;
                bool needsCustom = selected && profiles[dropdown.SelectedIndex] == DnsBootstrapProfile.Custom;
                custom.Visibility = needsCustom ? Visibility.Visible : Visibility.Collapsed;
                var valid = selected && (!needsCustom || DnsBootstrap.ValidCustom(custom.Text.Trim()));
                validation.Text = valid ? "" : L.T("节点解析必须使用有效公网 IP 的 HTTPS 或 TLS 地址");
                dialog.IsPrimaryButtonEnabled = valid;
            }
            dropdown.SelectionChanged += (_,_)=>Validate(); custom.TextChanged += (_,_)=>Validate(); Validate();
            if (!await ConfirmCancellableOperationAsync(dialog,token) || _closed || _shuttingDown ||
                !_model.LibraryViewUsable || initial != (_bootstrapProfile, _bootstrapEndpoint) ||
                dropdown.SelectedIndex < 0 || dropdown.SelectedIndex >= profiles.Length) return;
            var chosen = profiles[dropdown.SelectedIndex]; var value=custom.Text.Trim();
            if (chosen==DnsBootstrapProfile.Custom && !DnsBootstrap.ValidCustom(value)) return;
            _bootstrapProfile=chosen;
            // Preserve a valid prior custom address while visiting a preset,
            // without sending it to the service unless Custom is explicit.
            _bootstrapEndpoint=chosen==DnsBootstrapProfile.Custom ? value : initial.Item2;
            if (!TrySavePreferences())
            { (_bootstrapProfile,_bootstrapEndpoint)=initial; UpdateSettingDetails(); return; }
            MarkSettingsDirty(); UpdateSettingDetails();
        });
    }
}
