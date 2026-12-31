using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    // Called by both the native picker and drag-and-drop, inside RunCancellableAsync.
    private async Task PreviewProviderArchiveAsync(string path, CancellationToken token)
    {
        var preview = await _model.PreviewArchiveAsync(path, token);
        token.ThrowIfCancellationRequested();
        if (_closed || _shuttingDown || !_model.LibraryViewUsable) return;
        if (preview.Adds.Count == 0)
        {
            Toast(L.T("没有要添加的订阅；导出包中的节点配置已存在。"), MessageKind.Info);
            return;
        }
        var count = preview.Adds.Sum(item => (long)item.Parsed.Nodes.Count);
        var summary = L.F($"新增订阅：{preview.Adds.Count}；节点：{count}；已跳过重复项：{preview.Total - preview.Adds.Count}。");
        var policy = L.T("仅添加节点配置（可能包含节点密码）。不会替换已有订阅、恢复更新链接或分流设置，也不会连接网络。");
        var confirm = new ContentDialog
        {
            Title = L.T("从导出包添加订阅"), Content = summary + "\n\n" + policy,
            PrimaryButtonText = L.T("添加订阅"), CloseButtonText = L.T("取消"),
            DefaultButton = ContentDialogButton.Close, XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme
        };
        token.ThrowIfCancellationRequested();
        if (!await ConfirmCancellableOperationAsync(confirm, token) || !_model.LibraryViewUsable) return;
        ArchiveImportOutcome outcome;
        try { outcome = await _model.ImportArchiveAddsAsync(preview.Adds, token); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception)
        {
            Toast(L.T("未能完成订阅导入，请检查本地订阅文件是否可读写，然后重试。"), MessageKind.Error);
            return;
        }
        outcome = outcome.RefreshDetails(() => { RefreshHealthRings(); RefreshQuickNodes(); });
        var skipped = preview.Total - outcome.CommittedAdds;
        switch (outcome.Presentation)
        {
            case ArchivePresentation.LibraryReopenRequired:
                Toast(L.F($"已添加 {outcome.CommittedAdds} 份订阅，跳过 {skipped} 份。列表未完整刷新，请退出并重新打开 Weave。"), MessageKind.Error);
                break;
            case ArchivePresentation.DetailsRefreshFailed:
                Toast(L.F($"已添加 {outcome.CommittedAdds} 份订阅，跳过 {skipped} 份。部分显示信息未刷新，订阅已保存，无需重复导入。"), MessageKind.Warning);
                break;
            default:
                Toast(L.F($"导入完成。新增：{outcome.CommittedAdds}；跳过：{skipped}。"), MessageKind.Success);
                break;
        }

    }

    // Keep existing network sessions stoppable. This does not reload data, disconnect,
    // restart the app, or change any preference; a new app instance reads the vault.
    private void UpdateLibraryViewHold()
    {
        if (!_model.LibraryRequiresReopen) return;
        _failedRetries.BlockUntilReopen();
        ScheduleFailedRefreshSurface();
        LibraryReopenBar.Message = L.T(ArchiveLibraryPublication.ReopenMessage);
        LibraryReopenBar.IsOpen = true;
        // Canceling an already-owned reconnect stop remains safe even under
        // a library write hold: it prevents rather than starts a connection.
        if (_reconnectStopCancellation is null) ApplyBar.IsOpen = false;
        ImportPanel.IsEnabled = RoutesPanel.IsEnabled = SubscriptionsPanel.IsEnabled = NodesPanel.IsEnabled = false;
        ChooseExecutableButton.IsEnabled = RouteSaveButton.IsEnabled = false;
        ReceiveButton.IsEnabled = ConfirmTransferButton.IsEnabled = ShareStartButton.IsEnabled = DomainRulesBox.IsEnabled = DomainRuleSaveButton.IsEnabled = false;
        SubscriptionComboBox.IsEnabled = NodeComboBox.IsEnabled = QuickNodes.IsEnabled = QuickTestButton.IsEnabled = ExitSubscriptions.IsEnabled = false;
        ChainToggle.IsEnabled = ChainSubscription.IsEnabled = ChainNode.IsEnabled = false;
        RoutingSelector.IsEnabled = StrategySelector.IsEnabled = DnsSelector.IsEnabled = Ipv6Toggle.IsEnabled = StunToggle.IsEnabled = CustomDnsBox.IsEnabled = TunToggle.IsEnabled = SystemProxyToggle.IsEnabled = ChinaDirectToggle.IsEnabled = BootstrapDnsRow.IsEnabled = DefaultGroupRow.IsEnabled = false;
        RootGrid.AllowDrop = false;
        if (!_busy) ConnectButton.IsEnabled = _model.IsConnected || _connectCancellation is not null;
    }

    private bool RejectUnavailableLibrary()
    {
        if (_model.LibraryViewUsable) return false;
        Toast(L.T(_model.LibraryRequiresReopen ? ArchiveLibraryPublication.ReopenMessage : "正在保存订阅，请稍候。"), MessageKind.Error);
        return true;
    }

}
