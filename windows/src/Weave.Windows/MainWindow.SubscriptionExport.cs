using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;
using WinRT.Interop;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    // Shutdown must let a cancelled writer close and remove its own staging file
    // before ending the GUI process. Only one action can own this slot.
    private Task? _subscriptionExport;

    private async void ExportSubscriptions_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || !_dataLoaded || RejectUnavailableLibrary()) return;
        var selected = SubscriptionListView.SelectedItems.Cast<SubscriptionRecord>().ToArray();
        if (selected.Length == 0) { MessageText.Text = L.T("请先勾选要分享的订阅；未勾选的不会导出"); return; }
        var warning = new ContentDialog { Title = L.F($"导出 {selected.Length} 份订阅？"),
            Content = L.T("文件包含服务器和连接密码，不加密。请妥善保管，勿上传公开仓库。"),
            PrimaryButtonText = L.T("继续导出"), CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
            DefaultButton = ContentDialogButton.Close };
        if (await warning.ShowAsync() != ContentDialogResult.Primary || !_dataLoaded || RejectUnavailableLibrary()) return;

        var export = RunCancellableAsync(async token =>
        {
            var path = DesktopFilePicker.SaveZip(WindowNative.GetWindowHandle(this));
            if (path is null || !_dataLoaded || RejectUnavailableLibrary()) return;
            var providers = selected.Select(record => record.ProviderYaml).ToArray();
            string? previousCopy;
            try
            {
                previousCopy = await Task.Run(() => SubscriptionArchiveExport.Write(path, providers, token), token);
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested)
            {
                if (!_closed) MessageText.Text = L.T("导出已取消，未替换所选文件。");
                return;
            }
            catch (ArchiveRecoveryException ex)
            {
                if (!_closed) MessageText.Text = ex.Message;
                return;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or InvalidDataException)
            {
                if (!_closed) MessageText.Text = L.T("备份未保存。请检查可用空间、目录权限及文件占用后重试。");
                return;
            }
            if (!_closed) MessageText.Text = previousCopy is not null ? L.F($"新备份已保存；未能删除旧副本：{previousCopy}") : L.F($"已导出 {selected.Length} 份订阅。接收方解压后导入 YAML 即可。");
        });
        _subscriptionExport = export;
        try { await export; }
        finally { _subscriptionExport = null; }
    }
}
