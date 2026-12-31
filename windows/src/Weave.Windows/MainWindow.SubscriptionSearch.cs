using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _applyingSubscriptionSearch;
    private bool _subscriptionSearchActive;
    private LibrarySourceFilter _librarySource = LibrarySourceFilter.All;
    private LibraryOrder _libraryOrder = LibraryOrder.Original;
    private SubscriptionQuotaSortObserver? _libraryQuotaObserver;

    private static string LibrarySourceLabel(LibrarySourceFilter source) => source switch
    {
        LibrarySourceFilter.Remote => L.T("远程来源"),
        LibrarySourceFilter.Local => L.T("本地来源"),
        _ => L.T("全部来源")
    };

    private static string LibraryOrderLabel(LibraryOrder order) => order switch
    {
        LibraryOrder.Expiry => L.T("到期时间"),
        LibraryOrder.Remaining => L.T("剩余流量"),
        LibraryOrder.Updated => L.T("最近更新"),
        LibraryOrder.Nodes => L.T("节点数量"),
        _ => L.T("原顺序")
    };

    private bool CanChangeLibraryView() => !_closed && !_shuttingDown && _dataLoaded &&
        _page == "1" && _model.LibraryViewUsable;

    private void LibraryFilter_Click(object sender, RoutedEventArgs e)
    {
        LibraryFilterBar.Visibility = LibraryFilterBar.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible;
        UpdateSubscriptionSearchLabels();
    }

    private void LibrarySourceButton_Click(object sender, RoutedEventArgs e) =>
        OpenLibraryViewMenu(LibrarySourceButton, "LibrarySource", _librarySource, LibrarySourceLabel,
            selected => _librarySource = selected);

    private void LibraryOrderButton_Click(object sender, RoutedEventArgs e) =>
        OpenLibraryViewMenu(LibraryOrderButton, "LibraryOrder", _libraryOrder, LibraryOrderLabel,
            selected => _libraryOrder = selected);

    private void OpenLibraryViewMenu<T>(Button anchor, string group, T current,
        Func<T, string> label, Action<T> select) where T : struct, Enum
    {
        if (!CanChangeLibraryView()) return;
        var menu = new MenuFlyout();
        foreach (var choice in Enum.GetValues<T>())
        {
            var item = new RadioMenuFlyoutItem
            {
                Text = label(choice), GroupName = group,
                IsChecked = EqualityComparer<T>.Default.Equals(choice, current)
            };
            item.Click += (_, _) =>
            {
                if (!CanChangeLibraryView()) return;
                select(choice);
                ApplySubscriptionSearch();
                UpdateListHeights();
            };
            menu.Items.Add(item);
        }
        menu.ShowAt(anchor);
    }

    private void SubscriptionSearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (!_dataLoaded) return;
        ApplySubscriptionSearch();
        UpdateListHeights();
    }

    // The unfiltered library stays bound directly to its original observable store. A filtered view
    // never modifies the store or the independent exit selector. Preserve only selections that were
    // visible immediately before this projection: a hidden selection cannot reappear as a target.
    private void ApplySubscriptionSearch()
    {
        var query = new SubscriptionNameSearch(SubscriptionSearchBox.Text);
        _subscriptionSearchActive = !query.IsEmpty || _librarySource != LibrarySourceFilter.All;
        var target = SubscriptionLibraryProjection.Project(_model.Subscriptions, query, _librarySource, _libraryOrder);
        var source = SubscriptionListView.ItemsSource;
        bool same = ReferenceEquals(source, target) ||
            source is SubscriptionRecord[] prior && target is SubscriptionRecord[] next && prior.SequenceEqual(next);
        if (!same)
        {
            var selected = SubscriptionListView.SelectedItems.Cast<SubscriptionRecord>()
                .Select(row => row.Id).ToHashSet(StringComparer.Ordinal);
            _applyingSubscriptionSearch = true;
            try
            {
                SubscriptionListView.ItemsSource = target;
                foreach (var row in target)
                    if (selected.Contains(row.Id)) SubscriptionListView.SelectedItems.Add(row);
            }
            finally { _applyingSubscriptionSearch = false; }
        }
        var quotaOrder = SubscriptionLibraryProjection.IsQuotaOrder(_libraryOrder);
        if (quotaOrder && _libraryQuotaObserver is null && !_closed && !_shuttingDown)
            _libraryQuotaObserver = new(work => DispatcherQueue.TryEnqueue(() => work()), () =>
            {
                if (_closed || _shuttingDown || !_dataLoaded) return;
                ApplySubscriptionSearch();
                UpdateListHeights();
            });
        _libraryQuotaObserver?.Reconcile(target, quotaOrder);
        UpdateSubscriptionSearchLabels();
    }

    private void UpdateSubscriptionSearchLabels()
    {
        var total = _model.Subscriptions.Count;
        LibrarySourceButton.Content = LibrarySourceLabel(_librarySource);
        LibraryOrderButton.Content = LibraryOrderLabel(_libraryOrder);
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(LibrarySourceButton, L.F($"来源：{LibrarySourceLabel(_librarySource)}"));
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(LibraryOrderButton, L.F($"排序：{LibraryOrderLabel(_libraryOrder)}"));
        ToolTipService.SetToolTip(LibrarySourceButton, L.T("按订阅来源筛选；仅影响本次列表视图。"));
        ToolTipService.SetToolTip(LibraryOrderButton, L.T("按到期时间或剩余流量排序时，未知项排在末尾；仅影响本次列表视图。"));
        LibrarySearchPanel.Visibility = total > 0 || SubscriptionSearchBox.Text.Length > 0 ||
            _librarySource != LibrarySourceFilter.All || _libraryOrder != LibraryOrder.Original
            ? Visibility.Visible : Visibility.Collapsed;
        // An active filter or order is always visible; otherwise the two choices stay behind the filter button.
        if (_librarySource != LibrarySourceFilter.All || _libraryOrder != LibraryOrder.Original) LibraryFilterBar.Visibility = Visibility.Visible;
        var shown = SubscriptionListView.Items.Count;
        LibrarySearchSummary.Visibility = _subscriptionSearchActive && total > 0 ? Visibility.Visible : Visibility.Collapsed;
        LibrarySearchSummary.Text = shown == 0 ? L.T("没有匹配的订阅。") : L.F($"显示 {shown} / {total} 份订阅");
        bool hiddenExit = _subscriptionSearchActive && SubscriptionComboBox.SelectedItem is SubscriptionRecord picked &&
            !SubscriptionListView.Items.Contains(picked);
        var actionCount = SubscriptionListView.SelectedItems.Count;
        bool managementOnly = actionCount > 0 && (actionCount != 1 ||
            !ReferenceEquals(SubscriptionListView.SelectedItem, SubscriptionComboBox.SelectedItem));
        LibrarySearchHiddenExit.Visibility = hiddenExit || managementOnly ? Visibility.Visible : Visibility.Collapsed;
        LibrarySearchHiddenExit.Text = hiddenExit ? L.T("当前出口不在筛选结果中；节点列表保持不变。")
            : managementOnly ? L.F($"已选 {actionCount} 份用于管理，默认代理出口不变。普通点击或按 Enter 可切换。") : "";
    }

    // Explicit selection from the dashboard/import still determines the exit. If the current filter
    // hides it, clear the action selection instead of attempting to select a non-member.
    private void SyncVisibleLibraryExit(SubscriptionRecord picked, bool replace = false)
    {
        var previous = _syncingLibraryActions;
        _syncingLibraryActions = true;
        try
        {
            if (!SubscriptionListView.Items.Contains(picked)) SubscriptionListView.SelectedItems.Clear();
            else if (replace || !SubscriptionListView.SelectedItems.Contains(picked))
            {
                if (replace) SubscriptionListView.SelectedItems.Clear();
                SubscriptionListView.SelectedItem = picked;
            }
        }
        finally { _syncingLibraryActions = previous; }
        // A profile can already be selected for management. Home activation
        // still changes the desired exit and its actual node table.
        if (!ReferenceEquals(_shownProfile, picked)) ShowNodes(picked);
        UpdateSubscriptionSearchLabels();
    }
}