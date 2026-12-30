using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _manualProxyOpen;

    private async void AddManualProxy_Click(object sender, RoutedEventArgs e)
    {
        if (_manualProxyOpen || _busy || _closed || _shuttingDown || RejectUnavailableLibrary()) return;
        if (!_dataLoaded) { MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。"); return; }
        await RunCancellableAsync(async token =>
        {
            if (_closed || _shuttingDown || RootGrid.XamlRoot is null) return;
            _manualProxyOpen = true;
            try
            {
                var material = await ShowManualProxyAsync(token);
                token.ThrowIfCancellationRequested();
                if (material is null || _closed || _shuttingDown || RejectUnavailableLibrary()) return;
                // Add-only local material: exact duplicate is acknowledged, not
                // replaced, and no configured exit or unsaved import form changes.
                await ImportAndSelectNewAsync(() => _model.ImportManualProxyWithReceiptAsync(material, token),
                    updateGlobalDetails: true, anonymous: true, selectAsExit: false);
            }
            finally { _manualProxyOpen = false; }
        });
    }

    private async Task<ManualProxyMaterial?> ShowManualProxyAsync(CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var group = "manual-proxy-" + Guid.NewGuid().ToString("N");
        var socks = new RadioButton { GroupName = group, Content = "SOCKS5", IsChecked = true };
        var http = new RadioButton { GroupName = group, Content = "HTTP" };
        var https = new RadioButton { GroupName = group, Content = "HTTPS" };
        var modes = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10 };
        modes.Children.Add(socks); modes.Children.Add(http); modes.Children.Add(https);

        var name = new TextBox { Header = L.T("节点名称") };
        var host = new TextBox { Header = L.T("服务器地址"), PlaceholderText = "proxy.example.com" };
        var port = new TextBox { Header = L.T("端口"), PlaceholderText = "1080" };
        var user = new TextBox { Header = L.T("用户名（可选）") };
        var password = new PasswordBox { Header = L.T("密码（可选）"), PasswordRevealMode = PasswordRevealMode.Hidden };
        var sni = new TextBox { Header = L.T("TLS 服务器名称（可选）"), Visibility = Visibility.Collapsed };
        var notice = new TextBlock
        {
            Text = L.T("只添加本地节点，不连接或更改当前出口。HTTP/SOCKS5 不加密，请只使用信任的代理。"),
            TextWrapping = TextWrapping.Wrap,
        };
        var error = new TextBlock { Visibility = Visibility.Collapsed, TextWrapping = TextWrapping.Wrap };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(error, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
        var fields = new StackPanel { Spacing = 8 };
        foreach (var control in new UIElement[] { notice, modes, name, host, port, user, password, sni, error }) fields.Children.Add(control);
        void UpdateProtocol()
        {
            // Inactive TLS draft is not sent to a non-TLS protocol. Switching
            // back before committing preserves the user's typed optional SNI.
            sni.Visibility = https.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        }
        socks.Checked += (radio, args) => UpdateProtocol();
        http.Checked += (radio, args) => UpdateProtocol();
        https.Checked += (radio, args) => UpdateProtocol();

        var dialog = new ContentDialog
        {
            XamlRoot = RootGrid.XamlRoot,
            RequestedTheme = RootGrid.ActualTheme,
            Title = L.T("手动添加节点"),
            Content = new ScrollViewer { Content = fields, MaxHeight = 430, VerticalScrollBarVisibility = ScrollBarVisibility.Auto },
            PrimaryButtonText = L.T("添加"),
            CloseButtonText = L.T("取消"),
            DefaultButton = ContentDialogButton.Primary,
        };
        bool closing = false;
        ManualProxyMaterial? material = null;
        void TryHide()
        {
            if (closing) return;
            try { dialog.Hide(); }
            catch (Exception ex) when (ex is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
        }
        dialog.PrimaryButtonClick += (dialogSender, args) =>
        {
            material = null;
            if (_closed || _shuttingDown || token.IsCancellationRequested)
            { args.Cancel = true; TryHide(); return; }
            try
            {
                var count = (socks.IsChecked == true ? 1 : 0) + (http.IsChecked == true ? 1 : 0) + (https.IsChecked == true ? 1 : 0);
                var protocol = count != 1 ? (ManualProxyProtocol)(-1) :
                    https.IsChecked == true ? ManualProxyProtocol.Https : http.IsChecked == true ? ManualProxyProtocol.Http : ManualProxyProtocol.Socks5;
                material = ManualProxyDraft.Build(protocol, name.Text, host.Text, port.Text,
                    user.Text, password.Password, protocol == ManualProxyProtocol.Https ? sni.Text : "");
            }
            catch (ManualProxyValidationException violation)
            {
                args.Cancel = true;
                error.Text = ManualProxyValidationException.Describe(violation.Field, L.Language);
                error.Visibility = Visibility.Visible;
                Control focus = violation.Field switch
                {
                    ManualProxyField.Protocol => socks,
                    ManualProxyField.Name => name,
                    ManualProxyField.Host => host,
                    ManualProxyField.Port => port,
                    ManualProxyField.Username => user,
                    ManualProxyField.Password => password,
                    ManualProxyField.ServerName => sni,
                    _ => name,
                };
                focus.Focus(FocusState.Programmatic);
            }
            catch (InvalidDataException)
            {
                args.Cancel = true;
                error.Text = L.T("节点配置未通过验证，尚未保存。");
                error.Visibility = Visibility.Visible;
            }
        };
        dialog.Opened += (dialogSender, args) =>
        {
            if (token.IsCancellationRequested || _closed || _shuttingDown) TryHide();
            else name.Focus(FocusState.Programmatic);
        };
        dialog.Closing += (dialogSender, args) => closing = true;
        using var registration = token.Register(() =>
        {
            try { DispatcherQueue.TryEnqueue(TryHide); }
            catch (Exception ex) when (ex is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
        });
        try
        {
            token.ThrowIfCancellationRequested();
            var result = await dialog.ShowAsync();
            token.ThrowIfCancellationRequested();
            return !_closed && !_shuttingDown && result == ContentDialogResult.Primary ? material : null;
        }
        finally
        {
            closing = true;
            // No credentials enter the general paste draft or clipboard.
            try { password.Password = ""; user.Text = ""; sni.Text = ""; }
            catch (Exception ex) when (ex is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
        }
    }
}
