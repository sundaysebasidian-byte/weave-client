using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _applyingSubscriptionSearch;
    private bool _subscriptionSearchActive;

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
        _subscriptionSearchActive = !query.IsEmpty;
        IEnumerable<SubscriptionRecord> target = query.IsEmpty ? _model.Subscriptions :
            _model.Subscriptions.Where(record => query.Matches(record.Name)).ToArray();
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
        UpdateSubscriptionSearchLabels();
    }

    private void UpdateSubscriptionSearchLabels()
    {
        var total = _model.Subscriptions.Count;
        LibrarySearchPanel.Visibility = total > 0 || SubscriptionSearchBox.Text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        var shown = SubscriptionListView.Items.Count;
        LibrarySearchSummary.Visibility = _subscriptionSearchActive && total > 0 ? Visibility.Visible : Visibility.Collapsed;
        LibrarySearchSummary.Text = shown == 0 ? L.T("没有匹配的订阅。") : L.F($"显示 {shown} / {total} 份订阅");
        bool hiddenExit = _subscriptionSearchActive && SubscriptionComboBox.SelectedItem is SubscriptionRecord picked &&
            !SubscriptionListView.Items.Contains(picked);
        var actionCount = SubscriptionListView.SelectedItems.Count;
        bool managementOnly = actionCount > 0 && (actionCount != 1 ||
            !ReferenceEquals(SubscriptionListView.SelectedItem, SubscriptionComboBox.SelectedItem));
        LibrarySearchHiddenExit.Visibility = hiddenExit || managementOnly ? Visibility.Visible : Visibility.Collapsed;
        LibrarySearchHiddenExit.Text = hiddenExit ? L.T("当前出口不在搜索结果中；节点列表保持不变。")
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