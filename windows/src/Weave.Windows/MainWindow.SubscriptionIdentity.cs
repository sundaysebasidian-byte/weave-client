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
            ShowNodes(exit.Subscription?.Nodes);
            RefreshQuickNodes();
            UpdateDashboard();
        }
        finally { _replacingChoices = null; }
        MarkSettingsDirty();
    }

    // A new subscription is explicitly selected as before. Reimporting an existing
    // record only updates that provider; it is not a command to change exits.
    private async Task<SubscriptionRecord> ImportAndSelectNewAsync(Func<Task<SubscriptionRecord>> import)
    {
        var previousIds = _model.Subscriptions.Select(record => record.Id).ToHashSet(StringComparer.Ordinal);
        var record = await import();
        if (!_closed && !previousIds.Contains(record.Id))
            SubscriptionComboBox.SelectedItem = record;
        return record;
    }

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
