using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _summaryOpen;
    // Both fields are owned by the UI thread. Do not wait for a queued StatusChanged callback
    // to determine whether a completed run still belongs to the current network.
    private DiagnosticEvidenceIdentity? _diagnosticEvidenceIdentity;
    private Task? _diagnosticSaveTask;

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
            // All row and run-state fields are UI-owned and sampled without an await.
            var rows = (DiagnosticResults.ItemsSource as IEnumerable<ProbeResult> ?? Array.Empty<ProbeResult>()).Take(64).ToArray();
            var runState = _diagnosticRunState;
            // Timestamp before checking the monotonic model revision: if it changes during
            // the check, conservatively mark historical. A later change does not alter this preview.
            var previewedAt = DateTimeOffset.UtcNow;
            var historical = DiagnosticEvidenceIdentity.IsHistoricalAtPreview(_diagnosticsHistorical,
                runState != DiagnosticRunState.NotRun || rows.Any(row => !row.Pending), _diagnosticEvidenceIdentity,
                () => _model.NetworkRevision, () => _model.ActiveConnection, () => _model.IsConnected);
            var snapshot = DiagnosticSafeSummary.Capture(rows, historical, runState, _diagnosticsMeasuredAt, previewedAt);
            var cancellation = _lifetime.Token;
            string? notice = null;
            while (!_closed && !cancellation.IsCancellationRequested)
            {
                var content = new StackPanel { Spacing = 14 };
                content.Children.Add(new TextBlock { Text = L.T("此摘要固定在预览时刻，包括检测状态与时间，不含 IP、订阅或节点信息。网络或节点变化后，请重新检测并打开新摘要。复制后，其他应用可能读取剪贴板。"), TextWrapping = TextWrapping.Wrap });
                if (historical)
                    content.Children.Add(new TextBlock { Text = L.T("这是历史结果。当前连接已变化，或无法确认仍是同一次连接。"), TextWrapping = TextWrapping.Wrap });
                if (notice is not null)
                {
                    var status = new TextBlock { Text = L.T(notice), TextWrapping = TextWrapping.Wrap };
                    Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(status, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
                    content.Children.Add(status);
                }
                content.Children.Add(new TextBlock { Text = snapshot.Text, TextWrapping = TextWrapping.Wrap,
                    FontFamily = new Microsoft.UI.Xaml.Media.FontFamily("Consolas"), FontSize = 12, IsTextSelectionEnabled = true });
                var dialog = new ContentDialog { Title = L.T("脱敏检测摘要"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
                    Content = new ScrollViewer { MaxHeight = 420, Content = content },
                    PrimaryButtonText = L.T("复制"), SecondaryButtonText = L.T("保存文本"), CloseButtonText = L.T("取消"),
                    DefaultButton = ContentDialogButton.Close };
                var choice = await dialog.ShowAsync();
                if (_closed || cancellation.IsCancellationRequested) return;
                if (choice == ContentDialogResult.Primary)
                {
                    bool copied;
                    try
                    {
                        var package = new global::Windows.ApplicationModel.DataTransfer.DataPackage();
                        package.SetText(snapshot.Text);
                        copied = global::Windows.ApplicationModel.DataTransfer.Clipboard.SetContentWithOptions(package,
                            new global::Windows.ApplicationModel.DataTransfer.ClipboardContentOptions { IsAllowedInHistory = false, IsRoamable = false });
                    }
                    catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException or UnauthorizedAccessException)
                    { copied = false; }
                    if (!_closed) MessageText.Text = L.T(copied ? "已复制脱敏摘要" : "无法写入剪贴板，请重试");
                    return;
                }
                if (choice != ContentDialogResult.Secondary) return;
                try
                {
                    var path = DesktopFilePicker.SaveDiagnosticText(WinRT.Interop.WindowNative.GetWindowHandle(this));
                    if (_closed || cancellation.IsCancellationRequested) return;
                    if (path is null) { notice = null; continue; }
                    // Register before yielding the dispatcher so normal Close can cancel
                    // and wait for the task. No more than one save belongs to this preview.
                    var save = Task.Run(() => snapshot.SaveNew(path, cancellation), cancellation);
                    _diagnosticSaveTask = save;
                    try { await save; }
                    finally { if (ReferenceEquals(_diagnosticSaveTask, save)) _diagnosticSaveTask = null; }
                    if (!_closed) MessageText.Text = L.T("已保存脱敏摘要");
                    return;
                }
                catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { return; }
                catch (Exception error) when (error is IOException or InvalidDataException or UnauthorizedAccessException or
                    ArgumentException or NotSupportedException or System.ComponentModel.Win32Exception)
                {
                    // Reopen the exact frozen preview. A different destination may be chosen; never overwrite.
                    notice = "无法保存摘要，请选择新的 TXT 文件名。已有文件不会被覆盖；保存失败时可能保留临时文件。";
                }
            }
        }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException or UnauthorizedAccessException)
        { if (!_closed) MessageText.Text = L.T("无法打开脱敏摘要，请重试"); }
        finally { _summaryOpen = false; }
    }
}
