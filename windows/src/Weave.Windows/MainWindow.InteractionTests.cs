using System.Diagnostics;
using Microsoft.UI.Xaml;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private async Task<string> CheckNodeFilterScopeAsync()
    {
        // Stock isolated acceptance starts with an empty library, not a preview session.
        if (_model.IsConnected || _model.Subscriptions.Count != 0 || _missingSubscriptionId is not null ||
            _missingFixedNodeId is not null || SubscriptionComboBox.SelectedItem is not null || NodeComboBox.SelectedItem is not null)
            return "Node filter scope: SKIPPED (requires an empty disconnected fixture).";

        var fixtures = PreviewFixtures.Subscriptions().ToArray();
        var comboSource = SubscriptionComboBox.ItemsSource;
        var listSource = SubscriptionListView.ItemsSource;
        var previousProbeText = NodeTestText.Text;
        try
        {
            // Bind controls only. Never add fixtures to the model or its backing store.
            SubscriptionComboBox.ItemsSource = SubscriptionListView.ItemsSource = fixtures;
            SubscriptionListView.SelectedItem = fixtures[0];
            await Task.Yield();
            if (SubscriptionNodesList.ItemsSource is not NodeRow[] initial || initial.Length != fixtures[0].Nodes.Count)
                throw new InvalidOperationException("Initial subscription did not populate the node table.");
            const string syntheticProgress = "Synthetic probe progress";
            NodeTestText.Text = syntheticProgress;
            NodeSearchBox.Text = "not-a-preview-node";
            await Task.Yield();
            if (NodeTableNotice.Visibility != Visibility.Visible ||
                NodeTableNotice.Text != L.T("没有匹配的节点。试试清空搜索，或将地区切换为「全部」。") ||
                NodeTestText.Text != syntheticProgress)
                throw new InvalidOperationException("An empty search did not explain itself independently of probe progress.");
            RegionChips.SelectedIndex = _regionCodes.IndexOf("JP");
            NodeSearchBox.Text = "东京";
            await Task.Yield();
            if (_regionFilter != "JP" || SubscriptionNodesList.ItemsSource is not NodeRow[] { Length: 2 } ||
                NodeTableNotice.Visibility != Visibility.Collapsed)
                throw new InvalidOperationException("The first subscription was not filtered.");
            ShowNodes(PreviewFixtures.Subscriptions()[0]); // Same ID, fresh record and nodes.
            if (_regionFilter != "JP" || NodeSearchBox.Text != "东京" || SubscriptionNodesList.ItemsSource is not NodeRow[] { Length: 2 })
                throw new InvalidOperationException("A refresh discarded the current node filters.");
            SubscriptionListView.SelectedItem = fixtures[1];
            await Task.Yield();
            if (NodeSearchBox.Text.Length != 0 || RegionChips.SelectedIndex != 0 ||
                SubscriptionNodesList.ItemsSource is not NodeRow[] rows || rows.Length != fixtures[1].Nodes.Count ||
                rows.Any(row => row.Node is null || !fixtures[1].Nodes.Contains(row.Node)))
                throw new InvalidOperationException("The next subscription inherited filters or rows.");
        }
        finally
        {
            SubscriptionListView.SelectedItem = null;
            SubscriptionComboBox.SelectedItem = null;
            SubscriptionListView.ItemsSource = listSource;
            SubscriptionComboBox.ItemsSource = comboSource;
            NodeTestText.Text = previousProbeText;
            ShowNodes(null);
        }
        if (_shownSubscriptionId is not null || SubscriptionNodesList.ItemsSource is not NodeRow[] { Length: 0 } ||
            _model.Subscriptions.Count != 0 || SubscriptionComboBox.SelectedItem is not null || NodeComboBox.SelectedItem is not null)
            throw new InvalidOperationException("The empty subscription view was not restored.");
        return "Node filter scope: PASS (initial, no-match feedback, same ID, switch, empty).";
    }

    // Explicit acceptance mode, restricted to an isolated data directory and a capture run.
    private async Task CheckInteractionsAsync(string capture)
    {
        if (Environment.GetEnvironmentVariable("WEAVE_UI_SELF_TEST") != "1") return;
        if (string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT")))
            throw new InvalidOperationException("Interaction acceptance requires isolated user data.");
        var nodeScope = await CheckNodeFilterScopeAsync();
        var originalPage = _page;
        foreach (var page in AcceleratorPages)
        {
            NavigateTo(page);
            RootGrid.UpdateLayout();
            if (_pageElements[int.Parse(page)][0].Visibility != Visibility.Visible)
                throw new InvalidOperationException("Navigation did not show page " + page);
        }
        NavigateTo(originalPage);
        if (!_model.IsConnected)
        {
            RecheckNetwork_Click(this, new RoutedEventArgs());
            if (MessageText.Text != L.T("请先连接代理") || MessageBar.Opacity != 1)
                throw new InvalidOperationException("Disconnected network check did not explain its prerequisite.");
        }
        if (ShareLink.Text.Length == 0)
        {
            CopyShareLink_Click(this, new RoutedEventArgs());
            if (MessageText.Text != L.T("请先开始分享，再复制一次性链接。"))
                throw new InvalidOperationException("Empty sharing action did not explain its prerequisite.");
        }
        MessageClose_Click(this, new RoutedEventArgs());
        var disabledWhileBusy = false;
        var busy = RunActionAsync(async () =>
        {
            await Task.Yield();
            disabledWhileBusy = !ImportPanel.IsEnabled && !RoutesPanel.IsEnabled && !SubscriptionsPanel.IsEnabled;
        });
        await busy;
        if (!disabledWhileBusy) throw new InvalidOperationException("Busy controls must be visibly disabled.");
        if (!ImportPanel.IsEnabled || !RoutesPanel.IsEnabled || !SubscriptionsPanel.IsEnabled)
            throw new InvalidOperationException("Controls did not recover after the operation.");

        // A heartbeat on the UI dispatcher must keep running while the software artwork
        // renders. This catches accidentally moving rasterization back onto the UI thread.
        var watch = Stopwatch.StartNew();
        var previous = watch.Elapsed.TotalMilliseconds;
        double maxGap = 0;
        var ticks = 0;
        var timer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromMilliseconds(16);
        timer.Tick += (_, _) => { var now = watch.Elapsed.TotalMilliseconds; maxGap = Math.Max(maxGap, now - previous); previous = now; ticks++; };
        timer.Start();
        try
        {
            Knot.BeginWeaving(_knotPalette);
            await Task.Delay(1500);
            Knot.CompleteWeave(_knotPalette);
            await Task.Delay(1200);
            await Knot.WaitForRenderAsync();
        }
        finally { timer.Stop(); Knot.StopWeaving(); }
        if (ticks < 20 || maxGap > 500)
            throw new InvalidOperationException($"UI dispatcher stalled during animation: {ticks} ticks, {maxGap:F0} ms gap.");
        Knot.Apply(_knotPalette, KnotState.Idle);
        await Knot.WaitForRenderAsync();
        File.WriteAllText(capture + ".interaction.txt", $"Navigation and busy recovery passed. UI heartbeat: {ticks} ticks, maximum gap {maxGap:F1} ms. {nodeScope}");
    }
}
