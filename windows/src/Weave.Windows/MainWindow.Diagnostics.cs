using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _summaryOpen;

    private bool _proxySnapshotOpen;

    private async void CheckWindowsProxy_Click(object sender, RoutedEventArgs e)
    {
        if (_proxySnapshotOpen || _summaryOpen || _privacyOpen) return;
        _proxySnapshotOpen = true;
        try
        {
            var endpoint = _model.ActiveConnection;
            string line;
            var automatic = false;
            if (endpoint is null || !_model.IsConnected || _model.IsPreviewSession)
                line = "未连接 Weave，无法比较 Windows 手动代理入口。";
            else if (endpoint.RequiresTun)
                line = "本次连接使用 TUN。手动代理设置不能判断隧道是否可用。";
            else
            {
                var info = await Task.Run(() => WindowsProxyObservation.Read(endpoint.MixedPort));
                if (_closed) return;
                if (!ReferenceEquals(endpoint,_model.ActiveConnection) || !_model.IsConnected)
                    line = "未连接 Weave，无法比较 Windows 手动代理入口。";
                else
                {
                    automatic = info?.Automatic == true;
                    line = info?.Manual switch
                    {
                        null => "Windows 未返回当前用户的代理设置。",
                        ManualWebProxy.Weave => "读取时，Windows 的 HTTP 和 HTTPS 手动代理均指向本次 Weave 入口。",
                        ManualWebProxy.None => "读取时，Windows 没有设置手动代理。",
                        ManualWebProxy.Other => "读取时，Windows 手动代理使用的地址与本次 Weave 入口不完全一致。",
                        _ => "无法确认这组手动代理设置是否指向本次 Weave 入口。",
                    };
                }
            }
            var body = new StackPanel { Spacing = 12 };
            void AddLine(string key) => body.Children.Add(new TextBlock { Text = L.T(key), TextWrapping = TextWrapping.Wrap });
            AddLine(line);
            if (automatic) AddLine("Windows 启用了自动检测或代理脚本，可能选择不同入口。");
            AddLine("这只是本地设置快照，没有访问网站。浏览器策略、扩展和绕过规则仍可能改变实际路径。");
            var dialog = new ContentDialog { Title = L.T("系统代理快照"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
                Content = body, CloseButtonText = L.T("关闭面板"), DefaultButton = ContentDialogButton.Close };
            await dialog.ShowAsync();
        }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
        { if (!_closed) MessageText.Text = L.T("请先关闭当前面板，再查看连接"); }
        finally { _proxySnapshotOpen=false; }
    }


    private async void PreviewDiagnostics_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _privacyOpen || _summaryOpen || _proxySnapshotOpen) return;
        _summaryOpen = true;
        try
        {
            var summary = DiagnosticSafeSummary.Build(
                DiagnosticResults.ItemsSource as IEnumerable<ProbeResult> ?? Array.Empty<ProbeResult>(), _diagnosticsHistorical, _diagnosticRunState);
            var content = new StackPanel { Spacing = 14 };
            content.Children.Add(new TextBlock { Text = L.T("仅包含检测状态与耗时，不含 IP、订阅或节点信息。复制后，其他应用可能读取剪贴板。"), TextWrapping = TextWrapping.Wrap });
            content.Children.Add(new TextBlock { Text = summary, TextWrapping = TextWrapping.Wrap,
                FontFamily = new Microsoft.UI.Xaml.Media.FontFamily("Consolas"), FontSize = 12, IsTextSelectionEnabled = true });
            var dialog = new ContentDialog { Title = L.T("脱敏检测摘要"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
                Content = new ScrollViewer { MaxHeight = 420, Content = content },
                PrimaryButtonText = L.T("复制"), CloseButtonText = L.T("取消"), DefaultButton = ContentDialogButton.Close };
            if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
            var package = new global::Windows.ApplicationModel.DataTransfer.DataPackage();
            package.SetText(summary);
            var copied = global::Windows.ApplicationModel.DataTransfer.Clipboard.SetContentWithOptions(package,
                new global::Windows.ApplicationModel.DataTransfer.ClipboardContentOptions { IsAllowedInHistory = false, IsRoamable = false });
            MessageText.Text = L.T(copied ? "已复制脱敏摘要" : "无法写入剪贴板，请重试");
        }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException or UnauthorizedAccessException)
        { MessageText.Text = L.T("无法写入剪贴板，请重试"); }
        finally { _summaryOpen = false; }
    }
}
