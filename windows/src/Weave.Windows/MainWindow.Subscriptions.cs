using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private string? _missingFixedNodeId;
    private string? _missingSubscriptionId;

    private async Task<(ProfileRefreshResult Outcome, SubscriptionRecord Subject)> UpdateSubscriptionWithReviewAsync(
        SubscriptionRecord record, string name, string source, CancellationToken token, bool refreshOnly = false)
    {
        var selected = SubscriptionComboBox.SelectedItem as SubscriptionRecord;
        var nodeId = (NodeComboBox.SelectedItem as ProxyNode)?.Id ?? _missingFixedNodeId;
        async Task<bool> ConfirmAsync(SubscriptionRecord before, SubscriptionRecord after)
        {
            var retained = after.Nodes.Select(node => node.Id).ToHashSet();
            var previous = before.Nodes.Select(node => node.Id).ToHashSet();
            var removed = before.Nodes.Where(node => !retained.Contains(node.Id)).ToArray();
            var added = after.Nodes.Where(node => !previous.Contains(node.Id)).ToArray();
            var removedIds = removed.Select(node => node.Id).ToHashSet();
            var affected = _model.AppRoutes.Count(route => route.Target.SubscriptionId == before.Id &&
                route.Target.NodeId is { } id && removedIds.Contains(id));
            var text = new System.Text.StringBuilder(before.Name).AppendLine()
                .Append(before.Nodes.Count).Append(" → ").Append(after.Nodes.Count).AppendLine()
                .Append(L.T("新增节点")).Append(": ").Append(added.Length).AppendLine()
                .AppendLine(string.Join("\n", added.Take(40).Select(node => "+ " + node.Name)))
                .Append(L.T("移除节点")).Append(": ").Append(removed.Length).AppendLine()
                .AppendLine(string.Join("\n", removed.Take(40).Select(node => "− " + node.Name)))
                .Append(L.T("受影响的应用规则")).Append(": ").Append(affected).AppendLine()
                .AppendLine(L.T("仅列出前 40 个变化名称。确认后保存，当前连接仍使用旧配置，重新连接后生效。"));
            if (selected?.Id == before.Id && nodeId is not null && removedIds.Contains(nodeId))
                text.AppendLine(L.T("原固定节点已移除，请重新选择；不会自动切换出口"));
            var dialog = new ContentDialog {
                Title = L.T("订阅更新预览"),
                Content = new ScrollViewer { MaxHeight = 420, Content = new TextBlock { Text = text.ToString(), TextWrapping = TextWrapping.Wrap } },
                PrimaryButtonText = L.T("确认替换"), CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
                DefaultButton = ContentDialogButton.Close,
            };
            return await dialog.ShowAsync() == ContentDialogResult.Primary;
        }

        return refreshOnly
            ? await _model.RefreshWithReportAsync(record, token, ConfirmAsync)
            : await _model.EditWithReportAsync(record, name, source, token, ConfirmAsync, requireCurrentReference: true);
    }

    private static void RetireRefreshPresentation(SubscriptionRecord subject)
    {
        try { subject.RetireRefreshReport(); }
        catch (Exception)
        {
            // No fetch has happened yet; do not expose raw observer exception text.
            throw new InvalidOperationException(L.T("无法清除旧的刷新状态。本次尚未请求订阅。"));
        }
    }

    private void ReportRefreshPresentation(SubscriptionRecord subject, ProfileRefreshResult outcome)
    {
        // Use the exact subject acknowledged by the model, never a same-ID
        // replacement selected after the operation.
        if (!_model.IsCurrentProfileReference(subject))
            throw new InvalidOperationException(L.T(outcome == ProfileRefreshResult.Updated
                ? "订阅已保存，但列表已变化，请重新读取后再操作。" : "订阅在预览期间已变化，请重新读取"));
        try { subject.ReportRefresh(outcome); }
        catch (Exception)
        {
            // Acknowledged durable replacement stays acknowledged even if the
            // transient row label's observer fails; no retry is implied.
            throw new InvalidOperationException(L.T(outcome == ProfileRefreshResult.Updated
                ? "订阅已保存，但刷新状态未能显示。无需重复更新。" : "本次刷新结果未能显示。"));
        }
    }

    private async void UndoSubscriptionRefresh_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        var before = _model.Subscriptions.FirstOrDefault(record => record.Id == _model.UndoableSubscriptionId);
        if (before is null) { MessageText.Text = L.T("本次运行没有可撤销的订阅更新"); return; }
        var dialog = new ContentDialog {
            Title = L.T("撤销上次订阅更新"), Content = before.Name + "\n" + L.T("恢复更新前的节点和配置。当前连接不变，重连后生效。"),
            PrimaryButtonText = L.T("恢复"), CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot,
            RequestedTheme = RootGrid.ActualTheme, DefaultButton = ContentDialogButton.Close,
        };
        if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
        await RunActionAsync(async () => {
            await _model.UndoSubscriptionAsync(before, _lifetime.Token);
            MessageText.Text = L.T("已恢复上次更新前的订阅");
        });
    }

    private void DefaultNode_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (_replacingChoices is not null) return;
        if (NodeComboBox.SelectedItem is ProxyNode)
        {
            _missingFixedNodeId = null;
            NodeComboBox.PlaceholderText = L.T("自动选择 · 最低延迟");
        }
        SyncQuickSelection();
        UpdateDashboard();
        MarkSettingsDirty();
    }
}
