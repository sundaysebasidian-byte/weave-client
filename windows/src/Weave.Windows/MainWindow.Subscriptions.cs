using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private string? _missingFixedNodeId;
    private string? _missingSubscriptionId;

    private Task<ProfileRefreshReceipt> UpdateSubscriptionWithReviewAsync(
        SubscriptionRecord record, string name, string source, CancellationToken token, bool refreshOnly = false, SubscriptionOptions? options = null)
    {
        Task<bool> ConfirmAsync(SubscriptionRecord before, SubscriptionRecord after) =>
            before.ProviderYaml == after.ProviderYaml && before.Name == after.Name && before.Source == after.Source
                ? Task.FromResult(true) : ConfirmSubscriptionReplacementAsync(before, after, token);
        return refreshOnly
            ? _model.RefreshWithReportAsync(record, token, ConfirmAsync)
            : _model.EditWithReportAsync(record, name, source, token, ConfirmAsync, requireCurrentReference: true, options);
    }

    private async Task<bool> ConfirmSubscriptionReplacementAsync(SubscriptionRecord before, SubscriptionRecord after, CancellationToken token)
    {
        var beforeInput = ProfileReviewInput.Capture(before);
        var afterInput = ProfileReviewInput.Capture(after);
        // Parsing the bounded normalized provider bodies is pure work.
        // Do not block the dispatcher or read mutable controls on the worker.
        var diff = await Task.Run(() => ProfileReviewDiff.Compare(beforeInput, afterInput, token), token);
        token.ThrowIfCancellationRequested();
        bool StillReviewed() => !_closed && _dataLoaded && _model.LibraryViewUsable &&
            _model.IsCurrentProfileReference(before) && beforeInput.Matches(before) && afterInput.Matches(after);
        if (!StillReviewed()) throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));

        // The review describes the actual current rule and selection draft
        // at preview time, not controls captured before a remote fetch.
        (string? ExitProfile, string? ExitNode, string? EntryProfile, string? EntryNode) ReadChoices()
        {
            var chain = ChainToggle.IsOn && RoutingSelector.SelectedIndex != 2;
            return ((SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Id,
                (NodeComboBox.SelectedItem as ProxyNode)?.Id ?? _missingFixedNodeId,
                chain ? (ChainSubscription.SelectedItem as SubscriptionRecord)?.Id : null,
                chain ? (ChainNode.SelectedItem as ProxyNode)?.Id : null);
        }
        var routes = _model.AppRoutes.ToArray();
        var choices = ReadChoices();
        var impact = diff.Impact(_model.RoutesInUse, choices.ExitProfile, choices.ExitNode, choices.EntryProfile, choices.EntryNode);
        var text = WithSkipped(diff.Describe(impact, L.Language), after);
        var namedSnapshot = _model.NamedGroups;
        var namedImpact=NamedGroupProfileImpact.Inspect(namedSnapshot?.Groups,diff);
        if(!namedImpact.Verified) text+="\n\n"+L.T("策略组引用无法确认；更新后请核对策略组。");
        if(namedImpact.Removed>0) text+="\n\n"+L.F($"此更新将移除策略组的 {namedImpact.Removed} 个节点；重连前需重新选择，不会自动扩大出口。");
        if(namedImpact.Modified>0) text+="\n"+L.F($"此更新将修改策略组的 {namedImpact.Modified} 个节点配置。");
        var groupSnapshot = _defaultNodeGroups;
        string[] group;
        try { group = DefaultNodeSubset.ForProfile(groupSnapshot, before.Id); }
        catch (InvalidDataException) { group = []; }
        var nextIds = group.Length>0 ? after.Nodes.Select(n=>n.Id).ToHashSet(StringComparer.Ordinal) : null;
        int lost = group.Count(id=>nextIds is not null && !nextIds.Contains(id));
        if (lost>0) text+="\n\n"+L.F($"此更新将移除默认自动节点组中的 {lost} 个节点。重连前需重新选择；不会自动扩大出口。");
        var dialog = new ContentDialog {
            Title = L.T("订阅更新预览"),
            Content = new ScrollViewer { MaxHeight = 420, Content = new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap } },
            PrimaryButtonText = L.T("确认替换"), CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
            DefaultButton = ContentDialogButton.Close,
        };
        var approved = await ConfirmCancellableOperationAsync(dialog, token);
        token.ThrowIfCancellationRequested();
        if (approved && (!StillReviewed() || ReadChoices() != choices || groupSnapshot != _defaultNodeGroups || !ReferenceEquals(namedSnapshot,_model.NamedGroups) ||
            !routes.SequenceEqual(_model.AppRoutes, ReferenceEqualityComparer.Instance)))
            throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
        return approved;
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

    private void ReportRefreshPresentation(SubscriptionRecord subject, ProfileRefreshResult outcome, SubscriptionHttpFailure? httpFailure = null)
    {
        // Use the exact subject acknowledged by the model, never a same-ID
        // replacement selected after the operation.
        if (!_model.IsCurrentProfileReference(subject))
            throw new InvalidOperationException(L.T(outcome == ProfileRefreshResult.Updated
                ? "订阅已保存，但列表已变化，请重新读取后再操作。" : "订阅在预览期间已变化，请重新读取"));
        try { subject.ReportRefresh(outcome, httpFailure); }
        catch (Exception)
        {
            // Acknowledged durable replacement stays acknowledged even if the
            // transient row label's observer fails; no retry is implied.
            throw new InvalidOperationException(L.T(outcome == ProfileRefreshResult.Updated
                ? "订阅已保存，但刷新状态未能显示。无需重复更新。" : "本次刷新结果未能显示。"));
        }
    }

    private Task<ArchiveImportOutcome>? _undoCommit;

    private async void UndoSubscriptionRefresh_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _busy || !_dataLoaded || _page != "1" || RejectUnavailableLibrary()) return;
        // Exact references available at click time. A newer refresh or external
        // vault write cannot steal the selection while the dialog is open.
        var offered = _model.UndoableSubscriptionIds
            .Select(id => _model.Subscriptions.FirstOrDefault(record => record.Id == id))
            .OfType<SubscriptionRecord>().ToArray();
        if (offered.Length == 0) { MessageText.Text = L.T("本次运行没有可撤销的订阅更新"); return; }
        await RunCancellableAsync(async token =>
        {
            var before = offered[0];
            if (offered.Length > 1)
            {
                var picker = new ComboBox { ItemsSource = offered, DisplayMemberPath = "Name", SelectedIndex = 0,
                    HorizontalAlignment = HorizontalAlignment.Stretch };
                var panel = new StackPanel { Spacing = 10 };
                panel.Children.Add(new TextBlock { Text = L.T("选择要恢复的订阅。每份最多保留本次运行的上一次更新。"), TextWrapping = TextWrapping.Wrap });
                panel.Children.Add(picker);
                var choose = new ContentDialog
                {
                    Title = L.T("撤销订阅更新"), Content = panel, PrimaryButtonText = L.T("继续"),
                    CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot,
                    RequestedTheme = RootGrid.ActualTheme, DefaultButton = ContentDialogButton.Close
                };
                if (!await ConfirmCancellableOperationAsync(choose, token) ||
                    picker.SelectedItem is not SubscriptionRecord selected || !offered.Any(row => ReferenceEquals(row, selected))) return;
                before = selected;
            }
            var undoId = before.Id;
            bool StillCurrent() => !_closed && !_shuttingDown && _dataLoaded && _page == "1" &&
                _model.LibraryViewUsable && _model.UndoableSubscriptionIds.Contains(undoId, StringComparer.Ordinal) && _model.IsCurrentProfileReference(before);
            if (!StillCurrent()) { Toast(L.T("订阅在预览期间已变化，请重新读取"), MessageKind.Warning); return; }
            var dialog = new ContentDialog {
                Title = L.T("撤销上次订阅更新"), Content = before.Name + "\n" + L.T("恢复更新前的节点和配置。当前连接不变，重连后生效。"),
                PrimaryButtonText = L.T("恢复"), CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot,
                RequestedTheme = RootGrid.ActualTheme, DefaultButton = ContentDialogButton.Close,
            };
            if (!await ConfirmCancellableOperationAsync(dialog, token)) return;
            if (_closed || _shuttingDown) return;
            if (!StillCurrent()) { Toast(L.T("订阅在预览期间已变化，请重新读取"), MessageKind.Warning); return; }

            // The ExitCard owns default-exit choices, the ConnectionNote the
            // mode and tunnel chips. The mode selector in the routing page's
            // header and the selectors inside the detached chain flyout must be
            // disabled explicitly. Routes and management panels are already
            // disabled by RunActionAsync.
            // Read the frozen choices now, not before the confirmation.
            var priorEnabled = (Exit: ExitCard.IsEnabled, Note: ConnectionNote.IsEnabled, Routing: RoutingSelector.IsEnabled,
                ChainSubscription: ChainSubscription.IsEnabled, ChainNode: ChainNode.IsEnabled);
            ExitCard.IsEnabled = ConnectionNote.IsEnabled = RoutingSelector.IsEnabled = false;
            ChainSubscription.IsEnabled = ChainNode.IsEnabled = ChainToggle.IsEnabled = false;
            try
            {
                token.ThrowIfCancellationRequested();
                var exit = new SubscriptionChoice((SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Id ?? _missingSubscriptionId,
                    (NodeComboBox.SelectedItem as ProxyNode)?.Id ?? _missingFixedNodeId);
                var chain = _unresolvedChain.ForStorage((ChainSubscription.SelectedItem as SubscriptionRecord)?.Id,
                    (ChainNode.SelectedItem as ProxyNode)?.Id);
                var grouped=DefaultNodeSubset.ForProfile(_defaultNodeGroups,before.Id);
                var pending = _model.UndoSubscriptionAsync(before, exit, new(chain.Subscription, chain.Node), grouped, token);
                _undoCommit = pending;
                ArchiveImportOutcome receipt;
                try { receipt = await pending; }
                finally { if (ReferenceEquals(_undoCommit, pending)) _undoCommit = null; }
                if (_closed || _shuttingDown) return;
                // An actual durable restore is acknowledged even on late
                // cancellation. An older retry offer must not target it.
                _failedRetries.Retire(before);
                _failedRetries.BeginOperation();
                if (receipt.Presentation == ArchivePresentation.LibraryReopenRequired)
                {
                    _failedRetries.BlockUntilReopen();
                    Toast(L.T("已恢复并保存订阅，但列表未完整刷新。请退出并重新打开 Weave，无需再次撤销。"), MessageKind.Error);
                    return;
                }
                Toast(L.T("已恢复上次更新前的订阅"), MessageKind.Success);
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested)
            {
                if (!_closed && !_shuttingDown) Toast(L.T("已取消撤销，本次未恢复订阅。"), MessageKind.Warning);
            }
            catch (ProfileEditPhaseFailure error) when (error.Phase == ProfileEditPhase.Persistence)
            {
                _failedRetries.BlockUntilReopen();
                throw;
            }
            finally
            {
                // Permanent publication hold stays disabled. In a usable
                // library restore the same mode-sensitive child availability.
                if (!_closed && !_shuttingDown && _model.LibraryViewUsable)
                {
                    ExitCard.IsEnabled = priorEnabled.Exit;
                    ConnectionNote.IsEnabled = priorEnabled.Note;
                    RoutingSelector.IsEnabled = priorEnabled.Routing;
                    ChainSubscription.IsEnabled = priorEnabled.ChainSubscription;
                    ChainNode.IsEnabled = priorEnabled.ChainNode;
                    SubscriptionComboBox.IsEnabled = NodeComboBox.IsEnabled = QuickNodes.IsEnabled = ExitSubscriptions.IsEnabled =
                        ChainToggle.IsEnabled = RoutingSelector.SelectedIndex != (int)RoutingMode.Direct;
                }
            }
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
        SyncVisibleNodeExit();
        UpdateDashboard();
        UpdateDefaultGroupDetail();
        MarkSettingsDirty();
    }
}
