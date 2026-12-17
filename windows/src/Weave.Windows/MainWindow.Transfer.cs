using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;
using WinRT.Interop;
using System.Runtime.InteropServices.WindowsRuntime;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private OneTimeLanTransferServer? _transferServer;
    private IReadOnlyList<TransferSubscription> _pendingTransfer = Array.Empty<TransferSubscription>();
    private bool _cameraScanning;
    private int _shareCount;
    private void RefreshShareLanguage()
    {
        if (_transferServer is { } server && !server.Completion.IsCompleted)
        {
            ShareCode.Text = L.T("两端核对码  ") + server.Link.ConfirmationCode();
            ShareStatus.Text = L.F($"正在分享 {_shareCount} 份订阅 · 5 分钟有效 · 接收一次即关闭");
        }
        else ShareStatus.Text = L.T("尚未开始分享");
        RefreshReceivePreviewOrigin();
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
            await StopShareAsync();
            var host = LanAddress.SelectedItem as string ?? throw new InvalidOperationException(L.T("请选择连接手机的 Wi-Fi、热点或 USB 网络地址"));
            _transferServer = await Task.Run(() => new OneTimeLanTransferServer(host,
                selected.Select(record => new TransferSubscription(record.Name, record.Source, record.ProviderYaml)).ToArray()));
            ShareLink.Text = _transferServer.Link.Encode();
            _shareCount = selected.Length;
            ShareCode.Text = L.T("两端核对码  ") + _transferServer.Link.ConfirmationCode();
            ShareQr.Source = await QrTransfer.RenderAsync(ShareLink.Text);
            ShareQr.Visibility = Visibility.Visible;
            ShareStatus.Text = L.F($"正在分享 {selected.Length} 份订阅 · 5 分钟有效 · 接收一次即关闭");
            SendSection.IsExpanded = true; ReceiveSection.IsExpanded = false;
            NavigateTo("5");
            _ = ObserveTransferAsync(_transferServer);
        });
    }
    private async Task ObserveTransferAsync(OneTimeLanTransferServer server)
    {
        await server.Completion;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (_closed || !ReferenceEquals(server, _transferServer)) return;
            ShareStatus.Text = L.T("分享通道已关闭（已传送、超时或连接中断）。如接收未完成，请重新生成。");
            ShareQr.Source = null; ShareQr.Visibility = Visibility.Collapsed; ShareLink.Text = ""; ShareCode.Text = "";
        });
    }
    private async Task StopShareAsync()
    {
        var server = _transferServer; _transferServer = null;
        if (server is not null) await server.DisposeAsync();
        ShareQr.Source = null; ShareQr.Visibility = Visibility.Collapsed; ShareLink.Text = ""; ShareCode.Text = "";
        ShareStatus.Text = L.T("分享已停止");
    }
    private async void StopShare_Click(object sender, RoutedEventArgs e)
    {
        try { await StopShareAsync(); } catch { MessageText.Text = L.T("分享已关闭"); }
    }
    private void RefreshAddresses_Click(object sender, RoutedEventArgs e)
    {
        try { LanAddress.ItemsSource = OneTimeLanTransferServer.LocalAddresses(); LanAddress.SelectedIndex = 0; }
        catch (System.Net.NetworkInformation.NetworkInformationException) { MessageText.Text = L.T("无法读取网络接口"); }
    }
    private void CopyShareLink_Click(object sender, RoutedEventArgs e)
    {
        if (ShareLink.Text.Length == 0) { Toast(L.T("请先开始分享，再复制一次性链接。"), MessageKind.Warning); return; }
        CopyText(ShareLink.Text, L.T("已复制一次性链接，已请求禁用剪贴板历史和跨设备漫游；不要发到公开群聊"));
    }
    private long _receiveLinkRevision;
    private long _receiveCodeLinkRevision;
    private long _receiveDraftRevision;
    private bool _receivePreviewFromEarlierDraft;
    private bool _applyingReceivedSubscriptions;
    private readonly HashSet<SubscriptionRecord> _reflectedLibrarySelection = new(ReferenceEqualityComparer.Instance);

    private void ReceivePreview_SelectionChanged(object sender, SelectionChangedEventArgs e) => UpdateReceiveConfirmButton();

    private void UpdateReceiveConfirmButton()
    {
        if (ConfirmTransferButton is { } button)
            button.IsEnabled = !_applyingReceivedSubscriptions && ReceivePreview is { SelectedItems.Count: > 0 };
    }

    private void RefreshReceivePreviewOrigin()
    {
        ReceivePreviewOrigin.Text = _pendingTransfer.Count == 0 ? "" : _receivePreviewFromEarlierDraft
            ? L.T("这是较早一次接收请求的结果。请勾选要导入的订阅。")
            : L.T("这里显示的是刚收到的订阅。编辑上方信息不会改变这份预览。");
    }

    private void ClearReceivePreview()
    {
        _pendingTransfer = Array.Empty<TransferSubscription>(); ReceivePreview.ItemsSource = null;
        _receivePreviewFromEarlierDraft = false;
        UpdateReceiveConfirmButton();
        RefreshReceivePreviewOrigin();
        ReceiveConfirmArea.Visibility = Visibility.Collapsed;
    }

    // Observe edits synchronously without mutating controls in TextChanging.
    private void ReceiveLink_Changing(TextBox sender, TextBoxTextChangingEventArgs e)
    {
        _receiveLinkRevision++;
        _receiveDraftRevision++;
    }

    private void ReceiveCode_Changing(TextBox sender, TextBoxTextChangingEventArgs e)
    {
        _receiveCodeLinkRevision = _receiveLinkRevision;
        _receiveDraftRevision++;
    }

    private void ClearStaleReceiveCode()
    {
        if (_receiveCodeLinkRevision != _receiveLinkRevision && ReceiveCode is { Text.Length: > 0 } field)
            field.Text = "";
    }

    private void ReceiveLink_Changed(object sender, TextChangedEventArgs e) => ClearStaleReceiveCode();

    private async void ReceiveLan_Click(object sender, RoutedEventArgs e)
    {
        await RunCancellableAsync(async token =>
        {
            // Click and Enter can submit before the deferred TextChanged event.
            ClearStaleReceiveCode();
            var code = _receiveCodeLinkRevision == _receiveLinkRevision ? ReceiveCode.Text : "";
            var draft = _receiveDraftRevision;
            var link = LanTransferLink.Parse(ReceiveLink.Text);
            var began = false;
            try
            {
                if (code.Trim() != link.ConfirmationCode()) throw new InvalidDataException(L.T("请填写发送设备显示的六位核对码"));
                token.ThrowIfCancellationRequested();
                ClearReceivePreview();
                began = true;
                var received = await LanTransferClient.FetchAsync(link, token);
                // Gate the presentation on this continuation, even if the transport already returned success.
                token.ThrowIfCancellationRequested();
                _receivePreviewFromEarlierDraft = _receiveDraftRevision != draft;
                _pendingTransfer = received;
                ReceivePreview.ItemsSource = _pendingTransfer;
                if (_receivePreviewFromEarlierDraft) ReceivePreview.SelectedItems.Clear();
                else ReceivePreview.SelectAll();
                UpdateReceiveConfirmButton();
                RefreshReceivePreviewOrigin();
                ReceiveConfirmArea.Visibility = Visibility.Visible;
                MessageText.Text = _receivePreviewFromEarlierDraft ? ReceivePreviewOrigin.Text
                    : L.T("已解密，尚未写入。请确认勾选要导入的订阅；同源订阅会更新，不删除其他订阅。");
            }
            finally
            {
                System.Security.Cryptography.CryptographicOperations.ZeroMemory(link.Key);
                // An old transfer cannot clear a newer draft, including a re-scan of the same link.
                if (_receiveDraftRevision == draft)
                {
                    if (began) ReceiveLink.Text = "";
                    ReceiveCode.Text = "";
                }
            }
        });
    }
    private async void ConfirmTransfer_Click(object sender, RoutedEventArgs e)
    {
        var selected = ReceivePreview.SelectedItems.Cast<TransferSubscription>().ToArray();
        if (selected.Length == 0) { MessageText.Text = L.T("请先接收并选择订阅"); return; }
        await RunCancellableAsync(async token =>
        {
            _applyingReceivedSubscriptions = true;
            UpdateReceiveConfirmButton();
            try
            {
                var stored = await _model.StoreReceivedSubscriptionsAsync(selected, token);
                if (_closed) return; // The committed vault is authoritative on next launch.
                PublishReceivedRowsPreservingExit(stored);
                ClearReceivePreview();
                Toast(L.F($"已安全同步 {selected.Length} 份订阅；未选中的内容未导入。重新连接后应用新配置。"), MessageKind.Success);
            }
            finally
            {
                _applyingReceivedSubscriptions = false;
                UpdateReceiveConfirmButton();
            }
        });
    }
    private void PublishReceivedRowsPreservingExit(IReadOnlyList<SubscriptionRecord> stored)
    {
        if (stored.Count == 0) return;
        // Capture now, not before parsing/saving: the user could have picked another
        // exit (or Auto) from the connection page while storage was in progress.
        var current = SubscriptionComboBox.SelectedItem as SubscriptionRecord;
        var requestedPin = (NodeComboBox.SelectedItem as ProxyNode)?.Id ?? _missingFixedNodeId;
        var replacement = current is null ? null : stored.FirstOrDefault(row =>
            string.Equals(row.Id, current.Id, StringComparison.Ordinal));
        var selectedIds = SubscriptionListView.SelectedItems.OfType<SubscriptionRecord>()
            .Select(row => row.Id).ToHashSet(StringComparer.Ordinal);
        var rebound = false;
        _publishingStoredTransfer = true;
        try
        {
            _model.PublishStoredTransfer(stored);
            // ObservableCollection replacement can transiently clear selected objects.
            // Reattach only the latest intent, never the first incoming subscription.
            if (replacement is not null || !ReferenceEquals(SubscriptionComboBox.SelectedItem, current))
            {
                if ((replacement ?? current) is { } target) RestorePrimaryExitAfterReplacement(target, requestedPin);
                else
                {
                    SubscriptionComboBox.SelectedItem = null;
                    BindPrimaryExitCatalog(null);
                    NodeComboBox.SelectedItem = null;
                    ShowNodes(null);
                    RefreshQuickNodes();
                }
                rebound = true;
            }

            // Keep the Library's pre-publication selection and replace selected old
            // objects by ID only within the ListView's visible items.
            var visibleSelected = SubscriptionListView.Items.OfType<SubscriptionRecord>()
                .Where(row => selectedIds.Contains(row.Id)).ToHashSet();
            foreach (var row in SubscriptionListView.SelectedItems.OfType<SubscriptionRecord>().ToArray())
                if (!visibleSelected.Contains(row)) SubscriptionListView.SelectedItems.Remove(row);
            foreach (var row in visibleSelected)
                if (!SubscriptionListView.SelectedItems.Contains(row)) SubscriptionListView.SelectedItems.Add(row);
            // Snapshot this exact generation's restored object identities. A
            // delayed Add for a different selection is never treated as input.
            _reflectedLibrarySelection.Clear();
            foreach (var row in SubscriptionListView.SelectedItems.OfType<SubscriptionRecord>())
                _reflectedLibrarySelection.Add(row);
        }
        finally { _publishingStoredTransfer = false; }
        if (rebound) { UpdateDashboard(); MarkSettingsDirty(); }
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
            var link = LanTransferLink.Parse(value);
            System.Security.Cryptography.CryptographicOperations.ZeroMemory(link.Key);
            _receiveDraftRevision++; // A validated scan is a new draft even if its link has not changed.
            ReceiveLink.Text = value;
            ReceiveCode.Text = "";
            NavigateTo("5");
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
