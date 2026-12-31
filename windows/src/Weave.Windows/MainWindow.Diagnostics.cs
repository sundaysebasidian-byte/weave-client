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
    private Func<bool>? _proxySnapshotCurrent;
    private Action? _retireProxySnapshot;
    private Task? _proxySnapshotProbe;

    private void RetireProxySnapshotForShutdown()
    {
        var retire = _retireProxySnapshot;
        _retireProxySnapshot = null;
        _proxySnapshotCurrent = null; // no reentrant/stale callback can retire a replacement
        retire?.Invoke();
    }

    private void RetireProxySnapshotIfChanged()
    {
        if (_proxySnapshotCurrent is { } current && !current()) RetireProxySnapshotForShutdown();
    }

    private async void CheckWindowsProxy_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _proxySnapshotOpen || _summaryOpen || _privacyOpen) return;
        _proxySnapshotOpen = true;
        try
        {
            var endpoint = _model.ActiveConnection;
            var revision = _model.NetworkRevision;
            var lease = endpoint is null ? null : new SystemProxyPanelLease(endpoint, revision);
            bool StillCurrent() => lease?.CanUse(() => _model.NetworkRevision, () => _model.ActiveConnection,
                () => !_closed && !_shuttingDown && _model.IsConnected && !_model.IsPreviewSession) == true;
            var beganCurrent = StillCurrent();
            var snapshot = await SystemProxySnapshot.ReadAsync(endpoint, StillCurrent, port => Task.Run(() => WindowsProxyObservation.Read(port)));
            var observedAt = DateTimeOffset.UtcNow;
            if (_closed || _shuttingDown) return;
            var currentSnapshot = snapshot.Current && StillCurrent();
            const string retiredText = "连接或网络已变化。旧代理设置和本地测试结果已清除；关闭面板后重新检查。";
            string line = !currentSnapshot
                ? beganCurrent ? retiredText : "未连接 Weave，无法比较 Windows 手动代理入口。"
                : snapshot.Evidence?.Manual switch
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
            TextBlock AddLine(string text)
            {
                var block = new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap };
                body.Children.Add(block);
                return block;
            }
            var comparison = AddLine(L.T(line));
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(comparison, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
            TextBlock? time = currentSnapshot ? AddLine(L.F($"读取完成：{observedAt.ToLocalTime():yyyy-MM-dd HH:mm:ss zzz}（仅此时的本地设置）")) : null;
            TextBlock? tun = currentSnapshot && snapshot.UsesTun ? AddLine(L.T("使用 TUN 时，浏览器仍可能采用 Windows 手动代理。这里只比较代理入口，不验证 TUN 路由。")) : null;
            TextBlock? localOnly = currentSnapshot && endpoint is { UseSystemProxy: false, MixedPort: > 0 and <= 65535 }
                ? AddLine(L.T("本次未接管 Windows 系统代理。支持 HTTP/SOCKS5 的本机应用可手动使用：") +
                    "\n127.0.0.1:" + endpoint.MixedPort.ToString(System.Globalization.CultureInfo.InvariantCulture)) : null;
            Button? copyLocal = null;
            if (localOnly is not null && endpoint is { } manualEndpoint)
            {
                copyLocal = new Button { Content = L.T("复制本地代理入口"), HorizontalAlignment = HorizontalAlignment.Left };
                copyLocal.Click += (_, _) =>
                {
                    if (!StillCurrent()) { RetireProxySnapshotForShutdown(); return; }
                    CopyText("127.0.0.1:" + manualEndpoint.MixedPort.ToString(System.Globalization.CultureInfo.InvariantCulture), L.T("已复制本地代理入口"));
                };
                body.Children.Add(copyLocal);
            }
            TextBlock? automatic = currentSnapshot && snapshot.Evidence?.Automatic == true ? AddLine(L.T("Windows 启用了自动检测或代理脚本，可能选择不同入口。")) : null;
            TextBlock? bypass = currentSnapshot && snapshot.Evidence is { } proxyEvidence
                ? AddLine(proxyEvidence.BypassMessage) : null;
            AddLine(L.T("这只是本地设置快照，没有访问网站。浏览器策略、扩展和绕过规则仍可能改变实际路径。"));
            var dialog = new ContentDialog { Title = L.T("系统代理快照"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
                Content = body, CloseButtonText = L.T("关闭面板"), DefaultButton = ContentDialogButton.Close, IsPrimaryButtonEnabled = currentSnapshot };
            using var panelLife = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
            var panelToken = panelLife.Token;
            Task? pending = null;
            var result = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
            bool closing = false;
            void CancelPanelWork()
            {
                try { panelLife.Cancel(); }
                catch (AggregateException error) { System.Diagnostics.Debug.WriteLine("Proxy snapshot cancellation callback: " + error.GetType().Name); }
            }
            void RetireView()
            {
                lease?.Retire();
                CancelPanelWork();
                try
                {
                    // Keep the generic no-traffic caveat. Remove the old
                    // time/config/handshake observations and only this panel's action.
                    comparison.Text = L.T(retiredText);
                    dialog.IsPrimaryButtonEnabled = false;
                    if (time is not null) { time.Text = ""; time.Visibility = Visibility.Collapsed; }
                    if (tun is not null) { tun.Text = ""; tun.Visibility = Visibility.Collapsed; }
                    if (automatic is not null) { automatic.Text = ""; automatic.Visibility = Visibility.Collapsed; }
                    if (localOnly is not null) { localOnly.Text = ""; localOnly.Visibility = Visibility.Collapsed; }
                    if (copyLocal is not null) { copyLocal.IsEnabled = false; copyLocal.Visibility = Visibility.Collapsed; }
                    if (bypass is not null) { bypass.Text = ""; bypass.Visibility = Visibility.Collapsed; }
                    result.Text = ""; result.Visibility = Visibility.Collapsed;
                }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                {
                    System.Diagnostics.Debug.WriteLine("Proxy snapshot retirement view unavailable: " + error.GetType().Name);
                    try { dialog.Hide(); } // only our exact dialog, never another modal
                    catch (Exception hideError) when (hideError is InvalidOperationException or System.Runtime.InteropServices.COMException)
                    { System.Diagnostics.Debug.WriteLine("Proxy snapshot close unavailable: " + hideError.GetType().Name); }
                }
            }
            try
            {
                if (currentSnapshot)
                {
                    Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(result, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
                    body.Children.Add(result);
                    dialog.PrimaryButtonText = L.T("测试本地代理端口");
                    _proxySnapshotCurrent = StillCurrent;
                    _retireProxySnapshot = RetireView;

                    async Task RunOwnedProbeAsync(TaskCompletionSource drained)
                    {
                        try
                        {
                            dialog.IsPrimaryButtonEnabled = false;
                            result.Visibility = Visibility.Visible; result.Text = L.T("正在测试本地端口…");
                            // Guard once more after the native control updates.
                            if (panelToken.IsCancellationRequested || closing) return;
                            if (!StillCurrent()) { RetireProxySnapshotForShutdown(); return; }
                            var check = await SystemProxySnapshot.CheckLocalPortAsync(endpoint, StillCurrent, CoreReadinessProbe.ObserveLocalHandshakeAsync, panelToken);
                            if (panelToken.IsCancellationRequested || closing) return;
                            if (check == LocalProxyHandshake.Stale || !StillCurrent()) { RetireProxySnapshotForShutdown(); return; }
                            result.Text = L.T(check switch {
                                LocalProxyHandshake.Answered => "本地端口回应了 SOCKS5 握手。未访问网站；这不证明响应者是 Weave，也不验证外网或 TUN。",
                                LocalProxyHandshake.ConnectNotEstablished => "无法建立到本地代理端口的 TCP 连接。请先检查 Weave 是否仍在连接。没有访问网站。",
                                LocalProxyHandshake.HandshakeIncomplete => "本地 TCP 已连接，但握手未完成。未确认代理可用，也没有访问网站。",
                                LocalProxyHandshake.UnexpectedResponse => "本地端口已回应，但不是预期的 SOCKS5 匿名握手答复。未确认代理可用，也没有访问网站。",
                                _ => "本地端口测试未完成。未访问网站。",
                            });
                        }
                        catch (OperationCanceledException) when (panelToken.IsCancellationRequested) { }
                        catch (Exception error)
                        {
                            // The explicit diagnostic failed, not the app/network.
                            // Keep the original exception out of the user-facing text.
                            System.Diagnostics.Debug.WriteLine("Proxy snapshot test unavailable: " + error.GetType().Name);
                            try
                            {
                                if (!panelToken.IsCancellationRequested && !closing && StillCurrent())
                                    result.Text = L.T("本地端口测试未完成。未访问网站。");
                            }
                            catch (Exception uiError) when (uiError is InvalidOperationException or System.Runtime.InteropServices.COMException)
                            { RetireProxySnapshotForShutdown(); }
                        }
                        finally
                        {
                            try
                            {
                                if (!closing && !panelToken.IsCancellationRequested)
                                {
                                    if (StillCurrent()) dialog.IsPrimaryButtonEnabled = true;
                                    else RetireProxySnapshotForShutdown();
                                }
                            }
                            catch (Exception uiError) when (uiError is InvalidOperationException or System.Runtime.InteropServices.COMException)
                            { RetireProxySnapshotForShutdown(); }
                            finally { drained.TrySetResult(); }
                        }
                    }

                    dialog.PrimaryButtonClick += (sender, args) =>
                    {
                        args.Cancel = true; // Close remains the default
                        if (closing || panelToken.IsCancellationRequested || !dialog.IsPrimaryButtonEnabled || pending is { IsCompleted: false }) return;
                        if (!StillCurrent()) { RetireProxySnapshotForShutdown(); return; }
                        // Claim the task before native control changes or a
                        // synchronous completion. Close/shutdown sees the same drain.
                        var drained = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
                        _proxySnapshotProbe = pending = drained.Task;
                        _ = RunOwnedProbeAsync(drained);
                    };
                    // A model status callback can be queued before presentation.
                    if (!StillCurrent()) RetireProxySnapshotForShutdown();
                }
                dialog.Closing += (_, _) => { closing = true; lease?.Retire(); CancelPanelWork(); };
                await dialog.ShowAsync();
            }
            finally
            {
                closing = true;
                lease?.Retire();
                _proxySnapshotCurrent = null;
                _retireProxySnapshot = null;
                CancelPanelWork();
                // The original local handshake has a one-second deadline.
                // Keep the panel owner until its actual task has settled.
                if (pending is not null) await pending;
                if (ReferenceEquals(_proxySnapshotProbe, pending)) _proxySnapshotProbe = null;
            }
        }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
        { if (!_closed && !_shuttingDown) MessageText.Text = L.T("请先关闭当前面板，再查看连接"); }
        finally { _proxySnapshotOpen = false; }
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
                    CopyText(snapshot.Text, L.T("已复制脱敏摘要"));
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
