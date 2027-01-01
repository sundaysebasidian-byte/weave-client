using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private async void EditSavedRoute_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || _shuttingDown || _hiddenToTray || _minimized || !_dataLoaded || _page != "2" || RejectUnavailableLibrary() ||
            sender is not Button { Tag: WindowsAppRoute original } source) return;
        if (!CanActOnSavedRoute(original))
        {
            ScheduleSavedRouteSearch();
            Toast(L.T("当前规则已变化，未保存。请重新打开编辑。"), MessageKind.Warning);
            return;
        }
        if (!SavedRouteEditor.HasEditableName(original))
        {
            Toast(L.T("旧规则的进程名无效。请添加正确的新规则，并单独删除旧规则。"), MessageKind.Warning);
            return;
        }

        var visit = _pageVisits.Current;
        bool OwnsVisit() => !_closed && !_shuttingDown && !_hiddenToTray && !_minimized &&
            _dataLoaded && _page == "2" && _pageVisits.IsCurrent(visit);
        await RunActionAsync(async () =>
        {
            if (!OwnsVisit() || RejectUnavailableLibrary() ||
                !CanActOnSavedRoute(original)) return;
            var snapshot = _model.Subscriptions.ToArray();
            var groupSnapshot = _model.NamedGroups?.Groups;
            var initial = SavedRouteEditor.Initial(original, snapshot, groupSnapshot);

            var process = new TextBlock { Text = original.ProcessName, TextWrapping = TextWrapping.Wrap, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold };
            AutomationProperties.SetAutomationId(process, "SavedRouteProcess");
            var mode = new ComboBox { Header = L.T("出口类型"), HorizontalAlignment = HorizontalAlignment.Stretch,
                ItemsSource = new[] { L.T("自动测速"), L.T("固定节点"), L.T("直连"), L.T("阻止"), L.T("策略组") }, SelectedIndex = initial.Mode };
            var subscription = new ComboBox { Header = L.T("订阅"), PlaceholderText = L.T("请选择订阅"),
                HorizontalAlignment = HorizontalAlignment.Stretch };
            var node = new ComboBox { Header = L.T("固定节点（仅固定节点时使用）"), HorizontalAlignment = HorizontalAlignment.Stretch };
            AutomationProperties.SetAutomationId(mode, "SavedRouteMode");
            AutomationProperties.SetAutomationId(subscription, "SavedRouteSubscription");
            AutomationProperties.SetAutomationId(node, "SavedRouteNode");
            var group = new ComboBox { Header = L.T("策略组"), HorizontalAlignment = HorizontalAlignment.Stretch };
            AutomationProperties.SetAutomationId(group, "SavedRouteNamedGroup");
            AutomationProperties.SetName(group, L.T("策略组"));
            AutomationProperties.SetName(mode, L.T("出口类型"));
            AutomationProperties.SetName(subscription, L.T("订阅"));
            AutomationProperties.SetName(node, L.T("固定节点（仅固定节点时使用）"));

            static void Fill<T>(ComboBox box, IEnumerable<SavedRouteEditor.Choice<T>> choices, T? selected) where T : class
            {
                box.Items.Clear();
                ComboBoxItem? picked = null;
                foreach (var choice in choices)
                {
                    var item = new ComboBoxItem { Content = choice.Label, Tag = choice.Value };
                    AutomationProperties.SetName(item, choice.Label);
                    ToolTipService.SetToolTip(item, choice.Label);
                    box.Items.Add(item);
                    if (ReferenceEquals(choice.Value, selected)) picked = item;
                }
                // No default/first-item substitution for a missing target.
                box.SelectedItem = picked;
                if (picked is null) box.SelectedIndex = -1;
            }

            SubscriptionRecord? SelectedSubscription() => (subscription.SelectedItem as ComboBoxItem)?.Tag as SubscriptionRecord;
            ProxyNode? SelectedNode() => (node.SelectedItem as ComboBoxItem)?.Tag as ProxyNode;
            Fill(subscription, SavedRouteEditor.SubscriptionChoices(snapshot), initial.Subscription);
            Fill(node, SavedRouteEditor.NodeChoices(SelectedSubscription()?.Nodes ?? []), initial.Node);
            Fill(group, SavedRouteEditor.GroupChoices(groupSnapshot ?? []), initial.Named);
            NamedExitGroup? SelectedGroup() => (group.SelectedItem as ComboBoxItem)?.Tag as NamedExitGroup;

            var status = new TextBlock { TextWrapping = TextWrapping.Wrap };
            AutomationProperties.SetAutomationId(status, "SavedRouteStatus");
            AutomationProperties.SetLiveSetting(status, AutomationLiveSetting.Polite);
            var body = new StackPanel { Spacing = 12, MinWidth = 240 };
            body.Children.Add(process);
            body.Children.Add(mode);
            body.Children.Add(subscription);
            body.Children.Add(node);
            body.Children.Add(group);
            body.Children.Add(status);
            var dialog = new ContentDialog
            {
                Title = L.T("编辑分流规则"), Content = new ScrollViewer { MaxHeight = 420, Content = body }, XamlRoot = RootGrid.XamlRoot,
                RequestedTheme = RootGrid.ActualTheme, PrimaryButtonText = L.T("保存规则"),
                CloseButtonText = L.T("取消"), DefaultButton = ContentDialogButton.Close,
                IsPrimaryButtonEnabled = false,
            };
            AutomationProperties.SetAutomationId(dialog, "SavedRouteEditDialog");

            bool rebuilding = false;
            void Refresh()
            {
                if (rebuilding) return;
                subscription.Visibility = mode.SelectedIndex is 0 or 1 ? Visibility.Visible : Visibility.Collapsed;
                node.Visibility = mode.SelectedIndex == 1 ? Visibility.Visible : Visibility.Collapsed;
                group.Visibility = mode.SelectedIndex == 4 ? Visibility.Visible : Visibility.Collapsed;
                dialog.IsPrimaryButtonEnabled = false;
                if (!SavedRouteEditor.IsCurrent(original, _model.AppRoutes))
                    status.Text = L.T("当前规则已变化，未保存。请重新打开编辑。");
                else if (!SavedRouteEditor.TryTarget(mode.SelectedIndex, SelectedSubscription(), SelectedNode(),
                    _model.Subscriptions, out var selectedTarget, SelectedGroup(), _model.NamedGroups?.Groups))
                    status.Text = L.T("选择有效的出口后才能保存。现有规则保持不变。");
                else if (SavedRouteEditor.SameTarget(original.Target, selectedTarget))
                    status.Text = L.T("当前规则未改动。选择新出口即可保存。");
                else
                {
                    status.Text = L.T("仅修改这一条规则，重新连接后生效。");
                    dialog.IsPrimaryButtonEnabled = true;
                }
            }
            mode.SelectionChanged += (_, _) =>
            {
                if (mode.SelectedIndex != 1) node.SelectedItem = null;
                Refresh();
            };
            subscription.SelectionChanged += (_, _) =>
            {
                rebuilding = true;
                try { Fill(node, SavedRouteEditor.NodeChoices(SelectedSubscription()?.Nodes ?? []), null); }
                finally { rebuilding = false; }
                Refresh();
            };
            node.SelectionChanged += (_, _) => Refresh();
            group.SelectionChanged += (_, _) => Refresh();
            dialog.Opened += (_, _) =>
            {
                if (mode.SelectedIndex is 0 or 1 && SelectedSubscription() is null)
                    subscription.Focus(FocusState.Programmatic);
                else if (mode.SelectedIndex == 1 && SelectedNode() is null)
                    node.Focus(FocusState.Programmatic);
                else if (mode.SelectedIndex == 4 && SelectedGroup() is null) group.Focus(FocusState.Programmatic);
                else mode.Focus(FocusState.Programmatic);
            };
            Refresh();

            if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
            // A modal can outlive changes to the underlying row or subscription.
            // Apply consent only to the still-current row and exact selected objects.
            if (!OwnsVisit() || RejectUnavailableLibrary()) return;
            var selectedMode = mode.SelectedIndex;
            var selectedSubscription = SelectedSubscription();
            var selectedNode = SelectedNode();
            if (!SavedRouteEditor.TryReplacement(original, _model.AppRoutes, selectedMode,
                selectedSubscription, selectedNode, _model.Subscriptions, out var changed, SelectedGroup(), _model.NamedGroups?.Groups) ||
                !await _model.ReplaceExactSavedRouteAsync(original, selectedMode, selectedSubscription, selectedNode, SelectedGroup()))
            {
                Toast(L.T("当前规则已变化，未保存。请重新打开编辑。"), MessageKind.Warning);
                return;
            }
            MarkSettingsDirty();
            MessageText.Text = L.F($"已保存 {changed.ProcessName} 的分流规则；重新连接后生效");
        });

        // RunActionAsync has restored panel interaction. Never focus a recycled
        // container now representing another rule, or steal focus after navigation.
        if (OwnsVisit() && _model.LibraryViewUsable)
        {
            if (source.IsLoaded && source.IsEnabled && source.Tag is WindowsAppRoute current &&
                string.Equals(current.ProcessName, original.ProcessName, StringComparison.OrdinalIgnoreCase) &&
                CanActOnSavedRoute(current))
                source.Focus(FocusState.Programmatic);
            else if (SavedRouteSearch.Normalize(SavedRouteSearchBox.Text).Length != 0)
                SavedRouteSearchBox.Focus(FocusState.Programmatic);
            else RouteListView.Focus(FocusState.Programmatic);
        }
    }
}
