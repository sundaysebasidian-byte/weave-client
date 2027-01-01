using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private (SubscriptionChoice Exit, SubscriptionChoice Chain)? _replacingChoices;

    // Capture at publication, not when an asynchronous download starts:
    // a newer user choice made while waiting must not be overwritten.
    private void CaptureReplacementChoices()
    {
        if (!_dataLoaded || _closed) return;
        var chain = _unresolvedChain.ForStorage((ChainSubscription.SelectedItem as SubscriptionRecord)?.Id,
            (ChainNode.SelectedItem as ProxyNode)?.Id);
        _replacingChoices = (
            new((SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Id ?? _missingSubscriptionId,
                (NodeComboBox.SelectedItem as ProxyNode)?.Id ?? _missingFixedNodeId),
            new(chain.Subscription, chain.Node));
    }

    private void RestoreReplacementChoices()
    {
        if (_replacingChoices is not { } choices) return;
        try
        {
            if (_closed) return;
            var exit = choices.Exit.Resolve(_model.Subscriptions);
            SubscriptionComboBox.SelectedItem = exit.Subscription;
            NodeComboBox.ItemsSource = exit.Subscription?.Nodes;
            NodeComboBox.SelectedItem = exit.Node;
            _missingSubscriptionId = exit.Subscription is null ? choices.Exit.SubscriptionId : null;
            _missingFixedNodeId = exit.Node is null ? choices.Exit.NodeId : null;
            NodeComboBox.PlaceholderText = L.T(_missingFixedNodeId is null ? "自动选择 · 最低延迟" : "原固定节点已移除，请重新选择；不会自动切换出口");

            var chain = choices.Chain.Resolve(_model.Subscriptions);
            ChainSubscription.SelectedItem = chain.Subscription;
            ChainNode.ItemsSource = chain.Subscription?.Nodes;
            ChainNode.SelectedItem = chain.Node;
            _unresolvedChain.Restore(choices.Chain.SubscriptionId, choices.Chain.NodeId,
                chain.Subscription?.Id, chain.Node?.Id);
            RefreshChainPlaceholders();

            ClearQualityReport();
            if (exit.Subscription is { } picked) SyncVisibleLibraryExit(picked);
            ShowNodes(exit.Subscription);
            RefreshQuickNodes();
            UpdateDashboard();
        }
        finally { _replacingChoices = null; }
        MarkSettingsDirty();
    }

    // Select only a genuinely new provider, and never override a newer
    // deliberate home selection made while the file/network operation waited.
    private bool CanSelectImportedExit => _namedDefaultId is null && _missingSubscriptionId is null && _missingFixedNodeId is null;

    private async Task ImportAndSelectNewAsync(Func<Task<ProfileImportReceipt>> import,
        bool updateGlobalDetails = false, bool anonymous = false, bool selectAsExit = true)
    {
        var selectedBefore = SubscriptionComboBox.SelectedItem;
        ProfileImportReceipt receipt;
        try { receipt = await import(); }
        catch (ProfileEditPhaseFailure error) when (error.Phase == ProfileEditPhase.Persistence)
        {
            _failedRetries.BlockUntilReopen();
            throw;
        }
        if (_closed || _shuttingDown) return;
        if (receipt.Presentation != ArchivePresentation.Published)
        {
            _failedRetries.BlockUntilReopen();
            Toast(L.T(receipt.Disposition switch
            {
                ProfileImportDisposition.Updated => "订阅已更新并保存。列表未完整刷新，请退出并重新打开 Weave，无需重复导入。",
                ProfileImportDisposition.Unchanged => "相同本地配置已存在。列表未完整刷新，请退出并重新打开 Weave。",
                _ => "新订阅已保存。列表未完整刷新，请退出并重新打开 Weave，无需重复导入。",
            }), MessageKind.Error);
            return;
        }
        if (receipt.Disposition == ProfileImportDisposition.Declined)
        {
            Toast(L.T("已取消替换；原订阅及当前出口保持不变。"), MessageKind.Info);
            return;
        }
        if (receipt.Disposition == ProfileImportDisposition.Unchanged)
        {
            Toast(L.T(anonymous ? "相同本地配置已存在，已保留原订阅，未重复导入。" : "同源订阅内容无变化，保留原订阅和当前出口。"), MessageKind.Info);
            return;
        }
        if (receipt.Disposition == ProfileImportDisposition.Updated)
        {
            _failedRetries.BeginOperation();
            Toast(WithSkipped(L.T("已确认并更新订阅；重新连接后生效，可撤销上次更新。"), receipt.Record), MessageKind.Success);
            return;
        }
        var record = receipt.Record;
        try
        {
            if (!_model.IsCurrentProfileReference(record))
                throw new InvalidOperationException(L.T(ArchiveLibraryPublication.ReopenMessage));
            var selectionUnchanged = CanSelectImportedExit && ReferenceEquals(selectedBefore, SubscriptionComboBox.SelectedItem);
            if (selectAsExit && selectionUnchanged) SubscriptionComboBox.SelectedItem = record;
            if (updateGlobalDetails)
            {
                if (selectAsExit && selectionUnchanged && SubscriptionComboBox.SelectedItem is SubscriptionRecord picked)
                    SyncVisibleLibraryExit(picked, replace: true);
                RefreshHealthRings();
                RefreshQuickNodes();
            }
        }
        catch (Exception)
        {
            Toast(L.T("订阅已保存，但部分显示信息未刷新，无需重复导入。"), MessageKind.Warning);
            return;
        }
        Toast(WithSkipped(L.F($"已导入 {record.Name}，发现 {record.Nodes.Count} 个节点"), record), MessageKind.Success);
    }

    private static string WithSkipped(string message, SubscriptionRecord record) =>
        record.Skipped.Count == 0 ? message : message + "\n" + SkippedNode.Describe(record.Skipped);

    private Task ImportClipboardTextWithDetailsAsync(string name, string text,
        CancellationToken token, bool updateGlobalDetails) =>
        ImportAndSelectNewAsync(() => _model.ImportTextWithReceiptAsync(name, AnonymousClipboardImport.ManualSource,
            text, token, (before, after) => ConfirmSubscriptionReplacementAsync(before, after, token)),
            updateGlobalDetails, anonymous: AnonymousClipboardImport.IsIndependent(name, AnonymousClipboardImport.ManualSource));

    private void RefreshChainPlaceholders()
    {
        var selected = (ChainSubscription.SelectedItem as SubscriptionRecord)?.Id;
        var node = (ChainNode.SelectedItem as ProxyNode)?.Id;
        var saved = _unresolvedChain.ForStorage(selected, node);
        ChainSubscription.PlaceholderText = L.T(saved.Subscription is not null && selected is null
            ? "入口订阅不可用，请重新选择" : "请选择订阅");
        ChainNode.PlaceholderText = L.T(saved.Node is not null && node is null
            ? "入口节点不可用，请重新选择" : "请选择入口节点");
    }
}
