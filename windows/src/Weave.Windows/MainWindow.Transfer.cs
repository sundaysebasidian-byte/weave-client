using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;
using WinRT.Interop;
using System.Runtime.InteropServices.WindowsRuntime;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private readonly ShareOwnership<OneTimeLanTransferServer> _shareOwner = new();
    private Task _shareCleanup = Task.CompletedTask;
    private Task? _shareStartTask;
    private CancellationTokenSource? _shareStartupCancellation;
    private IReadOnlyList<TransferSubscription> _pendingTransfer = Array.Empty<TransferSubscription>();
    private bool _cameraScanning;
    private int _shareCount;
    private bool _sharePublished;
    private string _shareStatusKey = "尚未开始分享";
    private const string ShareFinished = "分享通道已关闭（已传送、超时或连接中断）。如接收未完成，请重新生成。";

    private void ClearSharePresentation(string status)
    {
        _sharePublished = false;
        _shareCount = 0;
        _shareStatusKey = status;
        ShareQr.Source = null; ShareQr.Visibility = Visibility.Collapsed;
        ShareLink.Text = ""; ShareCode.Text = ""; ShareCode.Visibility = Visibility.Collapsed;
        ShareStatus.Text = L.T(status);
    }

    private void RefreshShareLanguage()
    {
        if (_sharePublished && _shareOwner.Current is { } server && !server.Completion.IsCompleted)
        {
            ShareCode.Text = L.T("两端核对码  ") + server.Link.ConfirmationCode();
            ShareStatus.Text = L.F($"正在分享 {_shareCount} 份订阅 · 5 分钟有效 · 接收一次即关闭");
        }
        else ShareStatus.Text = L.T(_sharePublished ? ShareFinished : _shareStatusKey);
    }

    // Detach happens on the UI dispatcher before any await. Only the detached owner is retired.
    // Keep every outstanding retirement available to Stop/Shutdown, including natural completion.
    private Task QueueShareRetirement(OneTimeLanTransferServer? server)
    {
        if (server is null) return _shareCleanup;
        var disposal = server.DisposeAsync().AsTask();
        return _shareCleanup = _shareCleanup.IsCompletedSuccessfully ? disposal : Task.WhenAll(_shareCleanup, disposal);
    }

    private async Task AwaitShareRetirementAsync(Task cleanup)
    {
        try { await cleanup; }
        finally
        {
            if (ReferenceEquals(_shareCleanup, cleanup) && cleanup.IsCompleted) _shareCleanup = Task.CompletedTask;
        }
    }

    private async void ShareLan_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        var selected = SubscriptionListView.SelectedItems.Cast<SubscriptionRecord>().ToArray();
        if (selected.Length == 0) { MessageText.Text = L.T("先在订阅列表勾选要同步的订阅"); return; }
        await RunActionAsync(async () =>
        {
            var host = LanAddress.SelectedItem as string ?? throw new InvalidOperationException(L.T("请选择连接手机的 Wi-Fi、热点或 USB 网络地址"));
            var items = selected.Select(record => new TransferSubscription(record.Name, record.Source, record.ProviderYaml)).ToArray();
            var (revision, retired) = _shareOwner.Advance();
            ClearSharePresentation("正在准备分享…");
            using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
            _shareStartupCancellation = cancellation;
            var start = StartOwnedShareAsync(revision, host, items, QueueShareRetirement(retired), cancellation.Token);
            _shareStartTask = start;
            try { await start; }
            finally
            {
                if (ReferenceEquals(_shareStartTask, start)) _shareStartTask = null;
                if (ReferenceEquals(_shareStartupCancellation, cancellation)) _shareStartupCancellation = null;
            }
        });
    }

    private async Task StartOwnedShareAsync(ulong revision, string host, TransferSubscription[] items, Task prior, CancellationToken token)
    {
        OneTimeLanTransferServer? server = null;
        try
        {
            await AwaitShareRetirementAsync(prior);
            if (_closed || !_shareOwner.IsCurrent(revision)) return;
            token.ThrowIfCancellationRequested();
            server = await Task.Run(() => new OneTimeLanTransferServer(host, items), token);
            // Constructor/QR may finish after Stop or Close. Never publish a stale owner's link.
            if (_closed || token.IsCancellationRequested || !_shareOwner.TryOwn(revision, server))
            {
                await server.DisposeAsync();
                return;
            }
            var link = server.Link.Encode();
            var code = server.Link.ConfirmationCode();
            _ = ObserveTransferAsync(revision, server);
            var image = await QrTransfer.RenderAsync(link);
            if (_closed || token.IsCancellationRequested || !_shareOwner.IsOwner(revision, server) || server.Completion.IsCompleted) return;

            // All active presentation fields are published together, only after rendering succeeds.
            _shareCount = items.Length;
            _sharePublished = true;
            ShareLink.Text = link;
            ShareCode.Text = L.T("两端核对码  ") + code; ShareCode.Visibility = Visibility.Visible;
            ShareQr.Source = image; ShareQr.Visibility = Visibility.Visible;
            ShareStatus.Text = L.F($"正在分享 {items.Length} 份订阅 · 5 分钟有效 · 接收一次即关闭");
            SendSection.IsExpanded = true; ReceiveSection.IsExpanded = false;
            NavigateTo("5");
        }
        catch
        {
            if (server is not null && _shareOwner.ReleaseIfOwned(revision, server))
                await AwaitShareRetirementAsync(QueueShareRetirement(server));
            // A revoked action cannot overwrite the current generation's feedback.
            if (_closed || token.IsCancellationRequested || !_shareOwner.IsCurrent(revision)) return;
            ClearSharePresentation(ShareFinished);
            throw;
        }
    }

    private async Task ObserveTransferAsync(ulong revision, OneTimeLanTransferServer server)
    {
        try { await server.Completion; }
        catch (Exception) { /* The listener is closed in the server's finally; retire its key below. */ }
        if (!_shareOwner.ReleaseIfOwned(revision, server)) return;
        if (!_closed) ClearSharePresentation(ShareFinished);
        try { await AwaitShareRetirementAsync(QueueShareRetirement(server)); }
        catch (Exception) { if (!_closed && _shareOwner.IsCurrent(revision)) MessageText.Text = L.T("分享已关闭"); }
    }

    private async Task StopShareAsync()
    {
        var (revision, retired) = _shareOwner.Advance();
        ClearSharePresentation("正在停止分享…");
        var pending = _shareStartTask ?? Task.CompletedTask;
        var cleanup = AwaitShareRetirementAsync(QueueShareRetirement(retired));
        try
        {
            try { _shareStartupCancellation?.Cancel(); }
            finally { await Task.WhenAll(pending, cleanup); }
        }
        finally
        {
            if (_shareOwner.IsCurrent(revision)) ClearSharePresentation("分享已停止");
        }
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
        if (!_sharePublished || _shareOwner.Current is not { } server || server.Completion.IsCompleted || ShareLink.Text.Length == 0) { Toast(L.T("请先开始分享，再复制一次性链接。"), MessageKind.Warning); return; }
        CopyText(ShareLink.Text, L.T("已复制一次性链接，已请求禁用剪贴板历史和跨设备漫游；不要发到公开群聊"));
    }
    private async void ReceiveLan_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        if (!_dataLoaded) { MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。"); return; }
        await RunCancellableAsync(async token =>
        {
            _pendingTransfer = Array.Empty<TransferSubscription>(); ReceivePreview.ItemsSource = null;
            ReceiveConfirmArea.Visibility = Visibility.Collapsed;
            var link = LanTransferLink.Parse(ReceiveLink.Text);
            try
            {
                if (ReceiveCode.Text.Trim() != link.ConfirmationCode()) throw new InvalidDataException(L.T("请填写发送设备显示的六位核对码"));
                _pendingTransfer = await LanTransferClient.FetchAsync(link, token);
                ReceivePreview.ItemsSource = _pendingTransfer;
                ReceivePreview.SelectAll();
                ReceiveConfirmArea.Visibility = Visibility.Visible;
                MessageText.Text = L.T("已解密，尚未写入。请确认勾选要导入的订阅；同源订阅会更新，不删除其他订阅。");
            }
            finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(link.Key); ReceiveLink.Text = ""; ReceiveCode.Text = ""; }
        });
    }
    private async void ConfirmTransfer_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        if (!_dataLoaded) { MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。"); return; }
        var selected = ReceivePreview.SelectedItems.Cast<TransferSubscription>().ToArray();
        if (selected.Length == 0) { MessageText.Text = L.T("请先接收并选择订阅"); return; }
        await RunCancellableAsync(async token =>
        {
            await _model.ImportTransferAsync(selected, token);
            _pendingTransfer = Array.Empty<TransferSubscription>(); ReceivePreview.ItemsSource = null;
            ReceiveConfirmArea.Visibility = Visibility.Collapsed;
            MessageText.Text = L.F($"已安全同步 {selected.Length} 份订阅；未选中的内容未导入。重新连接后应用新配置。");
        });
    }
    private async void QrFile_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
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
            ReceiveLink.Text = value; NavigateTo("5");
            ReceiveSection.IsExpanded = true; SendSection.IsExpanded = false;
            MessageText.Text = L.T("已识别手机互传二维码，请核对发送端六位码再接收");
        }
        else if (Uri.TryCreate(value, UriKind.Absolute, out var uri) && uri.Scheme == "https")
        {
            NavigateTo("1"); SetImportOpen(true); SubscriptionUrlBox.Text = value;
            MessageText.Text = L.T("已识别订阅链接，请确认后点击导入");
        }
        else throw new InvalidDataException(L.T("二维码不是 HTTPS 订阅或 Weave 加密互传链接"));
    }

    private async void CameraQr_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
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
