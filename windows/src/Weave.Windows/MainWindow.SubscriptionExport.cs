using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;
using WinRT.Interop;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    // Own consent, native picker and writer as one operation. Shutdown waits
    // for this owner, including an already-open consent/picker and actual I/O.
    private Task? _subscriptionExport;

    private async void ExportSubscriptions_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _busy || _subscriptionExport is { IsCompleted: false } ||
            !_dataLoaded || _page != "1" || RejectUnavailableLibrary()) return;
        var visit = _pageVisits.Current;
        var selected = SubscriptionListView.SelectedItems.Cast<SubscriptionRecord>().ToArray();
        if (selected.Length == 0) { MessageText.Text = L.T("请先勾选要分享的订阅；未勾选的不会导出"); return; }
        // Consent applies to these exact provider records, not a same-ID
        // replacement or an already removed record. Revalidate across both
        // UI boundaries before opening a picker or handing material to I/O.
        bool SelectionStillCurrent(CancellationToken token)
        {
            if (_closed || _shuttingDown || token.IsCancellationRequested || !_dataLoaded ||
                _page != "1" || !_pageVisits.IsCurrent(visit) || _hiddenToTray || _minimized || RejectUnavailableLibrary()) return false;
            if (selected.All(_model.IsCurrentProfileReference)) return true;
            MessageText.Text = L.T("订阅在预览期间已变化，请重新读取");
            return false;
        }
        // Claim before the first native control transition or asynchronous
        // consent; a reentrant click cannot open a competing dialog/write.
        var owner = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        _subscriptionExport = owner.Task;
        try
        {
            await RunCancellableAsync(async token =>
            {
                if (!SelectionStillCurrent(token)) return;
                if (!await ConfirmSubscriptionExportAsync(selected.Length, token) || !SelectionStillCurrent(token)) return;
                string? path;
                try { path = DesktopFilePicker.SaveZip(WindowNative.GetWindowHandle(this)); }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException or System.ComponentModel.Win32Exception or IOException or UnauthorizedAccessException)
                {
                    if (!_closed && !_shuttingDown && !token.IsCancellationRequested)
                        MessageText.Text = L.T("备份未保存。请检查可用空间、目录权限及文件占用后重试。");
                    return;
                }
                if (path is null || !SelectionStillCurrent(token)) return;
                var providers = selected.Select(record => record.ProviderYaml).ToArray();
                string? previousCopy;
                try
                {
                    previousCopy = await Task.Run(() => SubscriptionArchiveExport.Write(path, providers, token), token);
                }
                catch (OperationCanceledException) when (token.IsCancellationRequested)
                {
                    if (!_closed && !_shuttingDown) MessageText.Text = L.T("导出已取消，未替换所选文件。");
                    return;
                }
                catch (ArchiveRecoveryException ex)
                {
                    if (!_closed && !_shuttingDown) MessageText.Text = ex.Message;
                    return;
                }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or InvalidDataException)
                {
                    if (!_closed && !_shuttingDown) MessageText.Text = L.T("备份未保存。请检查可用空间、目录权限及文件占用后重试。");
                    return;
                }
                if (!_closed && !_shuttingDown) MessageText.Text = previousCopy is not null ? L.F($"新备份已保存；未能删除旧副本：{previousCopy}") : L.F($"已导出 {selected.Length} 份订阅。接收方解压后导入 YAML 即可。");
            });
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            if (!_closed && !_shuttingDown) MessageText.Text = L.T("无法打开导出确认，请先关闭当前面板。");
        }
        finally
        {
            owner.TrySetResult();
            if (ReferenceEquals(_subscriptionExport, owner.Task)) _subscriptionExport = null;
        }
    }

    private async Task<bool> ConfirmSubscriptionExportAsync(int count, CancellationToken token)
    {
        if (_closed || _shuttingDown || token.IsCancellationRequested || RootGrid.XamlRoot is null) return false;
        var warning = new ContentDialog { Title = L.F($"导出 {count} 份订阅？"),
            Content = L.T("文件包含服务器和连接密码，不加密。请妥善保管，勿上传公开仓库。"),
            PrimaryButtonText = L.T("继续导出"), CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
            DefaultButton = ContentDialogButton.Close };
        bool closing = false;
        void TryHide()
        {
            if (closing) return;
            try { warning.Hide(); }
            catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
        }
        warning.Opened += (_, _) =>
        {
            if (_closed || _shuttingDown || token.IsCancellationRequested) TryHide();
        };
        warning.Closing += (_, _) => closing = true;
        using var registration = token.Register(() =>
        {
            try { DispatcherQueue.TryEnqueue(TryHide); }
            catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
        });
        try
        {
            if (_closed || _shuttingDown || token.IsCancellationRequested) return false;
            var result = await warning.ShowAsync();
            return result == ContentDialogResult.Primary && !_closed && !_shuttingDown && !token.IsCancellationRequested;
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            if (!_closed && !_shuttingDown && !token.IsCancellationRequested)
                MessageText.Text = L.T("无法打开导出确认，请先关闭当前面板。");
            return false;
        }
        finally { closing = true; }
    }
}
