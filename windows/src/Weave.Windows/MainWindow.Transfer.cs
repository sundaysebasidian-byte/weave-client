using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;
using WinRT.Interop;
using System.Runtime.InteropServices.WindowsRuntime;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private readonly SharePublication<OneTimeLanTransferServer> _sharePublication = new();
    private ContentDialog? _shareCompatibilityDialog;
    private TransferReceivePreview? _receivePreview;
    private bool _cameraScanning;
    private int _shareCount;
    private string? _appliedLanAddress;
    private string? _explicitLanAddress;
    private bool _applyingLanAddresses;
    private void ReceiveLink_BeforeTextChanging(TextBox sender, TextBoxBeforeTextChangingEventArgs args)
    {
        // Only a real edit invalidates a manually entered code; leave passive updates alone.
        if (_initialized && !string.Equals(sender.Text, args.NewText, StringComparison.Ordinal)) ResetReceiveCode();
    }

    private void ResetReceiveCode()
    {
        if (ReceiveCode.Text.Length != 0) ReceiveCode.Text = "";
        ReceiveCode.ClearUndoRedoHistory();
    }

    private void RefreshShareLanguage()
    {
        if (_sharePublication.Active is { } server && !server.Completion.IsCompleted)
        {
            ShareCode.Text = L.T("两端核对码  ") + server.Link.ConfirmationCode();
            RefreshActiveShareStatus(server);
        }
        else ShareStatus.Text = L.T("尚未开始分享");
        RefreshReceivePreviewLanguage();
        UpdateReceiveDraftUi();
    }

    private void RefreshActiveShareStatus(OneTimeLanTransferServer server)
    {
        var status = L.F($"正在分享 {_shareCount} 份订阅 · 5 分钟有效 · 接收一次即关闭");
        if (ShareAddressChoice.IsWindowsLinkLocal(server.Link.Host))
            status += "\n" + L.T("此地址不支持 Android，可用于 Windows 之间分享。");
        ShareStatus.Text = status;
    }

    private void RefreshReceivePreviewLanguage()
    {
        if (_receivePreview is not { } current) return;
        var hadValidSelection = current.TryGetPositions(ReceivePreview.SelectedItems.ToArray(), out var chosenPositions);
        current.Relabel(L.Language);
        ReceivePreview.ItemsSource = current.Rows;
        ReceivePreview.SelectedItems.Clear();
        if (!hadValidSelection) return;
        foreach (var position in chosenPositions)
            ReceivePreview.SelectedItems.Add(current.Rows[position]);
    }

    private async void ShareLan_Click(object sender, RoutedEventArgs e)
    {
        var selected = SubscriptionListView.SelectedItems.Cast<SubscriptionRecord>().ToArray();
        if (selected.Length == 0) { MessageText.Text = L.T("先在订阅列表勾选要同步的订阅"); return; }
        if (selected.Any(record => LanTransferCodec.ExceedsNameByteLimit(record.Name)))
        {
            MessageText.Text = L.T("本次未发送。所选订阅中有名称过长，请缩短名称或取消勾选后重试。");
            return;
        }
        await RunActionAsync(async () =>
        {
            if (_shuttingDown || _shareCompatibilityDialog is not null || _sharePublication.TryBegin() is not { } intent) return;
            try
            {
                var host = LanAddress.SelectedItem as string ?? throw new InvalidOperationException(L.T("请选择连接手机的 Wi-Fi、热点或 USB 网络地址"));
                var windowsOnly = ShareAddressChoice.IsWindowsLinkLocal(host);
                var decision = windowsOnly ? await ConfirmWindowsOnlyShareAsync(intent.Cancellation.Token) : ContentDialogResult.None;
                if (_closed || _shuttingDown || !_sharePublication.IsCurrent(intent)) return;
                if (decision == ContentDialogResult.Secondary)
                {
                    NavigateTo("5");
                    SendSection.IsExpanded = true;
                    ReceiveSection.IsExpanded = false;
                    LanAddress.Focus(FocusState.Programmatic);
                    return;
                }
                var allowedForWindows = decision == ContentDialogResult.Primary;
                if (windowsOnly && !allowedForWindows) return;
                bool Eligible() => !_closed && !_shuttingDown &&
                    ShareAddressChoice.CanUseAfterReview(host, LanAddress.SelectedItem as string, allowedForWindows);
                if (!Eligible())
                {
                    MessageText.Text = L.T("分享地址已变化，请重试。");
                    return;
                }
                if (windowsOnly) _explicitLanAddress = host;

                await _sharePublication.StageAsync(intent, Eligible,
                    () => Task.Run(() => new OneTimeLanTransferServer(host,
                        selected.Select(record => new TransferSubscription(record.Name, record.Source, record.ProviderYaml)).ToArray())),
                    async server =>
                    {
                        var link = server.Link.Encode();
                        return (Link: link, Bitmap: await QrTransfer.RenderAsync(link));
                    },
                    server => !server.Completion.IsCompleted,
                    () => ClearShareDisplay("分享已停止"),
                    (server, visual) =>
                    {
                        _shareCount = selected.Length;
                        ShareLink.Text = visual.Link;
                        ShareCode.Text = L.T("两端核对码  ") + server.Link.ConfirmationCode();
                        ShareQr.Source = visual.Bitmap;
                        ShareQr.Visibility = Visibility.Visible;
                        RefreshActiveShareStatus(server);
                        SendSection.IsExpanded = true; ReceiveSection.IsExpanded = false;
                        NavigateTo("5");
                        _ = ObserveTransferAsync(server);
                    });
            }
            catch (Exception) when (_closed || _shuttingDown || !_sharePublication.IsCurrent(intent))
            {
                // A superseded factory/render/disposal cannot overwrite the active screen with a late error.
            }
            finally { _sharePublication.Finish(intent); }
        });
    }

    private async Task<ContentDialogResult> ConfirmWindowsOnlyShareAsync(CancellationToken token)
    {
        if (RootGrid.XamlRoot is not { } root || _shareCompatibilityDialog is not null) return ContentDialogResult.None;
        var dialog = new ContentDialog
        {
            Title = L.T("Android 无法接收此链接"),
            Content = new TextBlock { Text = L.T("Android 不接受所选地址。可以继续发给 Windows；若要发给 Android，请选择其他局域网地址。"), TextWrapping = TextWrapping.Wrap },
            PrimaryButtonText = L.T("继续发给 Windows"),
            SecondaryButtonText = L.T("选择其他地址"),
            CloseButtonText = L.T("取消"),
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = root,
            RequestedTheme = RootGrid.ActualTheme,
        };
        _shareCompatibilityDialog = dialog;
        var showing = ShowOwnedShareDialogAsync(dialog);
        try { return await showing.WaitAsync(token); }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            _ = IgnoreWithdrawnShareDialogAsync(showing);
            return ContentDialogResult.None;
        }
    }

    private async Task<ContentDialogResult> ShowOwnedShareDialogAsync(ContentDialog dialog)
    {
        try { return await dialog.ShowAsync(); }
        finally { if (ReferenceEquals(dialog, _shareCompatibilityDialog)) _shareCompatibilityDialog = null; }
    }

    private static async Task IgnoreWithdrawnShareDialogAsync(Task showing)
    {
        try { await showing; }
        catch { /* A canceled modal no longer owns sharing UI. */ }
    }

    private void InvalidateShareDraft()
    {
        _sharePublication.Invalidate();
        HideShareCompatibilityDialog();
    }

    private void HideShareCompatibilityDialog()
    {
        try { _shareCompatibilityDialog?.Hide(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            // The ticket was already canceled; teardown does not depend on the dialog finishing.
        }
    }

    private async Task ObserveTransferAsync(OneTimeLanTransferServer server)
    {
        try { await server.Completion; }
        catch { /* The exact active owner still needs retirement if serving failed. */ }
        DispatcherQueue.TryEnqueue(() => _ = RetireObservedShareAsync(server));
    }

    private async Task RetireObservedShareAsync(OneTimeLanTransferServer server)
    {
        try
        {
            await _sharePublication.ClearIfActiveAsync(server, () =>
                ClearShareDisplay("分享通道已关闭（已传送、超时或连接中断）。如接收未完成，请重新生成。"));
        }
        catch { /* The obsolete link was detached before disposal; don't overwrite newer UI. */ }
    }

    private void ClearShareDisplay(string message)
    {
        if (_closed || _shuttingDown) return;
        ShareQr.Source = null; ShareQr.Visibility = Visibility.Collapsed; ShareLink.Text = ""; ShareCode.Text = "";
        ShareStatus.Text = L.T(message);
    }

    private async Task StopShareAsync()
    {
        void Clear() => ClearShareDisplay("分享已停止");
        if (_shuttingDown)
        {
            var closing = _sharePublication.CloseAsync(Clear);
            try { HideShareCompatibilityDialog(); }
            finally { await closing; }
            return;
        }
        InvalidateShareDraft();
        await _sharePublication.ClearAsync(Clear);
    }

    private async void StopShare_Click(object sender, RoutedEventArgs e)
    {
        try { await StopShareAsync(); } catch { /* Already detached; a late disposal error is not current UI. */ }
    }
    private void LanAddress_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized || _closed || _applyingLanAddresses) return;
        var address = LanAddress.SelectedItem as string;
        if (string.Equals(address, _appliedLanAddress, StringComparison.Ordinal)) return;
        _appliedLanAddress = address;
        if (address is not null) _explicitLanAddress = address;
        InvalidateShareDraft();
    }

    private void RefreshAddresses_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            var addresses = OneTimeLanTransferServer.LocalAddresses();
            var current = LanAddress.SelectedItem as string;
            var explicitlySelected = current is not null && !string.Equals(current, _appliedLanAddress, StringComparison.Ordinal)
                ? current : _explicitLanAddress;
            var next = ShareAddressChoice.Pick(addresses, explicitlySelected);
            if (!string.Equals(current, next.Address, StringComparison.Ordinal)) InvalidateShareDraft();
            _applyingLanAddresses = true;
            try
            {
                _appliedLanAddress = next.Address;
                _explicitLanAddress = next.PreservedExplicit ? next.Address : null;
                LanAddress.ItemsSource = addresses;
                LanAddress.SelectedItem = next.Address;
            }
            finally { _applyingLanAddresses = false; }
        }
        catch (System.Net.NetworkInformation.NetworkInformationException) { MessageText.Text = L.T("无法读取网络接口"); }
    }
    private void CopyShareLink_Click(object sender, RoutedEventArgs e)
    {
        if (ShareLink.Text.Length == 0) { Toast(L.T("请先开始分享，再复制一次性链接。"), MessageKind.Warning); return; }
        CopyText(ShareLink.Text, L.T("已复制一次性链接，已请求禁用剪贴板历史和跨设备漫游；不要发到公开群聊"));
    }
    private void ReceiveDraft_TextChanged(object sender, TextChangedEventArgs e) => UpdateReceiveDraftUi();

    private bool IsReceiveDraftReady((int Digits, bool HasOther) code) =>
        !_busy && !string.IsNullOrWhiteSpace(ReceiveLink.Text) && code is (LanConfirmationInput.Length, false);

    private void UpdateReceiveDraftUi()
    {
        if (!_initialized || _closed) return;
        var code = LanConfirmationInput.Describe(ReceiveCode.Text);
        ReceiveButton.IsEnabled = IsReceiveDraftReady(code);
        var progress = FormattableString.Invariant($"{code.Digits}/{LanConfirmationInput.Length}");
        if (code.HasOther) progress += " · " + L.T("确认码只能填写数字。");
        if (ReceiveCodeProgress.Text != progress) ReceiveCodeProgress.Text = progress;
    }

    private async void ReceiveLan_Click(object sender, RoutedEventArgs e)
    {
        if (!_initialized || _closed || !IsReceiveDraftReady(LanConfirmationInput.Describe(ReceiveCode.Text))) return;
        await RunCancellableAsync(async token =>
        {
            _receivePreview = null; ReceivePreview.ItemsSource = null;
            ReceiveConfirmArea.Visibility = Visibility.Collapsed;
            var link = LanTransferLink.Parse(ReceiveLink.Text);
            try
            {
                if (!LanConfirmationInput.Matches(ReceiveCode.Text, link.ConfirmationCode())) throw new InvalidDataException(L.T("请填写发送设备显示的六位核对码"));
                var received = await LanTransferClient.FetchAsync(link, token);
                _receivePreview = TransferReceivePreview.Create(received, L.Language);
                ReceivePreview.ItemsSource = _receivePreview.Rows;
                ReceivePreview.SelectAll();
                ReceiveConfirmArea.Visibility = Visibility.Visible;
                MessageText.Text = L.T("已解密，尚未写入。请确认勾选要导入的订阅；同源订阅会更新，不删除其他订阅。");
            }
            finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(link.Key); ReceiveLink.Text = ""; ReceiveCode.Text = ""; }
        });
    }
    private async void ConfirmTransfer_Click(object sender, RoutedEventArgs e)
    {
        var choices = ReceivePreview.SelectedItems.ToArray();
        if (choices.Length == 0) { MessageText.Text = L.T("请先接收并选择订阅"); return; }
        var current = _receivePreview;
        if (current is null || !current.TryGetPositions(choices, out _))
        {
            MessageText.Text = L.T("接收预览已更新，请重新勾选后确认。");
            return;
        }
        await RunCancellableAsync(async token =>
        {
            if (!ReferenceEquals(_receivePreview, current) || !current.TryGetItems(choices, out var selected))
            {
                MessageText.Text = L.T("接收预览已更新，请重新勾选后确认。");
                return;
            }
            await _model.ImportTransferAsync(selected, token);
            if (!ReferenceEquals(_receivePreview, current)) return;
            _receivePreview = null; ReceivePreview.ItemsSource = null;
            ReceiveConfirmArea.Visibility = Visibility.Collapsed;
            MessageText.Text = L.F($"已安全同步 {selected.Length} 份订阅；未选中的内容未导入。重新连接后应用新配置。");
        });
    }
    private async void QrFile_Click(object sender, RoutedEventArgs e)
    {
        await RunActionAsync(async () =>
        {
            var path = DesktopFilePicker.Open(WindowNative.GetWindowHandle(this), L.T("二维码图片\0*.png;*.jpg;*.jpeg;*.bmp;*.webp\0\0"));
            if (path is null) return;
            var value = await QrTransfer.ReadAsync(path);
            AcceptQr(value);
        });
    }
    private void AcceptQr(string value)
    {
        if (value.StartsWith("weave://", StringComparison.OrdinalIgnoreCase))
        {
            if (!_initialized) return;
            var link = LanTransferLink.Parse(value);
            System.Security.Cryptography.CryptographicOperations.ZeroMemory(link.Key);
            ResetReceiveCode(); // A newly validated scan needs a fresh code even if its link is identical.
            ReceiveLink.Text = value; NavigateTo("5");
            ReceiveSection.IsExpanded = true; SendSection.IsExpanded = false;
            MessageText.Text = L.T("已识别手机互传二维码，请核对发送端六位码再接收");
        }
        else if (Uri.TryCreate(value, UriKind.Absolute, out var uri) && uri.Scheme == "https")
        {
            SubscriptionUrlBox.Text = value; NavigateTo("1");
            MessageText.Text = L.T("已识别订阅链接，请确认后点击导入");
        }
        else throw new InvalidDataException(L.T("二维码不是 HTTPS 订阅或 Weave 加密互传链接"));
    }

    private async void CameraQr_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _cameraScanning) return;
        _cameraScanning = true;
        var preview = new Image { Width = 480, Height = 360 };
        var panel = new StackPanel { Spacing = 12 };
        panel.Children.Add(preview);
        panel.Children.Add(new TextBlock { Text = L.T("对准订阅或 Weave 互传二维码。图像只在本机识别，不保存、不上传。"), TextWrapping = TextWrapping.Wrap });
        var dialog = new ContentDialog { Title = L.T("扫描二维码"), Content = panel, CloseButtonText = L.T("完成"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme };
        string? scanned = null;
        var renderPending = 0;
        var active = true;
        Microsoft.UI.Xaml.Media.Imaging.WriteableBitmap? previewBitmap = null;
        await using var scanner = new CameraQrScanner();
        scanner.Preview += (pixels, width, height) =>
        {
            if (!active || Interlocked.Exchange(ref renderPending, 1) != 0) return;
            if (!DispatcherQueue.TryEnqueue(async () =>
            {
                try
                {
                    if (!active) return;
                    if (previewBitmap is null || previewBitmap.PixelWidth != width || previewBitmap.PixelHeight != height)
                        previewBitmap = new Microsoft.UI.Xaml.Media.Imaging.WriteableBitmap(width, height);
                    using var stream = previewBitmap.PixelBuffer.AsStream();
                    await stream.WriteAsync(pixels);
                    previewBitmap.Invalidate(); preview.Source = previewBitmap;
                }
                catch (Exception error) when (error is System.Runtime.InteropServices.COMException or ObjectDisposedException) { }
                finally { Volatile.Write(ref renderPending, 0); }
            })) Volatile.Write(ref renderPending, 0);
        };
        scanner.Found += value => DispatcherQueue.TryEnqueue(() => { if (active) { scanned = value; dialog.Hide(); } });
        try
        {
            await scanner.StartAsync();
            if (scanned is null) await dialog.ShowAsync();
            if (scanned is not null) AcceptQr(scanned);
        }
        catch (Exception error) when (error is UnauthorizedAccessException or System.Runtime.InteropServices.COMException or InvalidOperationException or InvalidDataException)
        { MessageText.Text = L.T("无法扫描：请检查 Windows 摄像头权限，或改用二维码图片 / 链接。"); }
        finally { active = false; preview.Source = null; _cameraScanning = false; }
    }
}
