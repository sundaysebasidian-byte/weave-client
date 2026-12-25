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
            bool StillCurrent() => !_closed && ReferenceEquals(endpoint, _model.ActiveConnection) &&
                _model.IsConnected && !_model.IsPreviewSession;
            var snapshot = await SystemProxySnapshot.ReadAsync(endpoint, StillCurrent, port => Task.Run(() => WindowsProxyObservation.Read(port)));
            if (_closed) return;
            string line = !snapshot.Current ? "未连接 Weave，无法比较 Windows 手动代理入口。" : snapshot.Evidence?.Manual switch
            {
                null => "Windows 未返回当前用户的代理设置。",
                ManualWebProxy.Weave => "读取时，Windows 的 HTTP 和 HTTPS 手动代理均指向本次 Weave 入口。",
                ManualWebProxy.HttpOnlyWeave => "Windows 的 HTTP 手动代理地址与本次 Weave 入口完全一致；HTTPS 地址不完全一致。",
                ManualWebProxy.HttpsOnlyWeave => "Windows 的 HTTPS 手动代理地址与本次 Weave 入口完全一致；HTTP 地址不完全一致。",
                ManualWebProxy.None => "读取时，Windows 没有设置手动代理。",
                ManualWebProxy.Other => "读取时，Windows 手动代理使用的地址与本次 Weave 入口不完全一致。",
                _ => "无法确认这组手动代理设置是否指向本次 Weave 入口。",
            };
            var body = new StackPanel { Spacing = 12 };
            void AddLine(string key) => body.Children.Add(new TextBlock { Text = L.T(key), TextWrapping = TextWrapping.Wrap });
            AddLine(line);
            if (snapshot.UsesTun) AddLine("使用 TUN 时，浏览器仍可能采用 Windows 手动代理。这里只比较代理入口，不验证 TUN 路由。");
            if (snapshot.Evidence?.Automatic == true) AddLine("Windows 启用了自动检测或代理脚本，可能选择不同入口。");
            AddLine("这只是本地设置快照，没有访问网站。浏览器策略、扩展和绕过规则仍可能改变实际路径。");
            var dialog = new ContentDialog { Title = L.T("系统代理快照"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
                Content = body, CloseButtonText = L.T("关闭面板"), DefaultButton = ContentDialogButton.Close };
            using var panelLife = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
            var panelToken = panelLife.Token;
            if (snapshot.Current)
            {
                var result = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(result, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
                body.Children.Add(result);
                dialog.PrimaryButtonText = L.T("测试本地代理端口");
                dialog.PrimaryButtonClick += async (_, args) =>
                {
                    args.Cancel = true; // keep the snapshot open; Close remains the default
                    if (!dialog.IsPrimaryButtonEnabled || panelToken.IsCancellationRequested) return;
                    dialog.IsPrimaryButtonEnabled = false;
                    result.Visibility = Visibility.Visible; result.Text = L.T("正在测试本地端口…");
                    try
                    {
                        var check = await SystemProxySnapshot.CheckLocalPortAsync(endpoint, StillCurrent, CoreReadinessProbe.ObserveLocalHandshakeAsync, panelToken);
                        if (!panelToken.IsCancellationRequested) result.Text = L.T(check switch {
                            LocalProxyHandshake.Answered => "本地端口回应了 SOCKS5 握手。未访问网站；这不证明响应者是 Weave，也不验证外网或 TUN。",
                            LocalProxyHandshake.ConnectNotEstablished => "无法建立到本地代理端口的 TCP 连接。请先检查 Weave 是否仍在连接。没有访问网站。",
                            LocalProxyHandshake.HandshakeIncomplete => "本地 TCP 已连接，但握手未完成。未确认代理可用，也没有访问网站。",
                            LocalProxyHandshake.UnexpectedResponse => "本地端口已回应，但不是预期的 SOCKS5 匿名握手答复。未确认代理可用，也没有访问网站。",
                            _ => "连接已改变。请关闭面板，再检查当前连接。",
                        });
                    }
                    catch (OperationCanceledException) when (panelToken.IsCancellationRequested) { }
                    finally { if (!panelToken.IsCancellationRequested) dialog.IsPrimaryButtonEnabled = StillCurrent(); }
                };
            }
            dialog.Closing += (_, _) => panelLife.Cancel();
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
