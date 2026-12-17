using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _nodeHistoryOpen;
    private Action? _refreshNodeHistory;

    private async void NodeHistory_Click(object sender, RoutedEventArgs e)
    {
        // Do not use the main list selection to browse history: changing it changes the exit.
        if (_closed || _shuttingDown || _nodeHistoryOpen || RootGrid.XamlRoot is not { } root ||
            _shownSubscription is not { } owner || !_model.Subscriptions.Contains(owner) ||
            SubscriptionNodesList.ItemsSource is not NodeRow[] { Length: > 0 } visible) return;
        var chooser = new ComboBox
        {
            Header = L.T("节点"),
            ItemsSource = visible,
            DisplayMemberPath = nameof(NodeRow.PickerLabel),
            HorizontalAlignment = HorizontalAlignment.Stretch,
        };
        var current = SubscriptionNodesList.SelectedItem as NodeRow;
        chooser.SelectedItem = current is not null && Array.IndexOf(visible, current) >= 0 ? current : visible[0];
        var summary = new TextBlock { TextWrapping = TextWrapping.Wrap };
        var samples = new TextBlock { TextWrapping = TextWrapping.Wrap };
        var panel = new StackPanel { Spacing = 12 };
        panel.Children.Add(chooser);
        panel.Children.Add(new TextBlock
        {
            Text = L.T("仅显示本次运行已记录的样本，不会再次测速，也不代表当前网络状态。"),
            TextWrapping = TextWrapping.Wrap,
        });
        panel.Children.Add(summary);
        panel.Children.Add(new ScrollViewer { MaxHeight = 260, Content = samples });

        bool invalidated = false;
        void Invalidate(string message)
        {
            invalidated = true;
            chooser.IsEnabled = false;
            summary.Text = message;
            samples.Text = "";
        }
        void Refresh()
        {
            if (invalidated || _closed || _shuttingDown) return;
            if (!ReferenceEquals(_shownSubscription, owner) || !_model.Subscriptions.Contains(owner))
            {
                Invalidate(L.T("订阅已变化，请关闭后重新打开。"));
                return;
            }
            if (chooser.SelectedItem is not NodeRow { Node: { } node }) return;
            if (!owner.Nodes.Contains(node))
            {
                Invalidate(L.T("此节点已变化，请关闭后重新打开。"));
                return;
            }
            var snapshot = NodeProbeSnapshot.Create(_history.For(owner)?.Read(node).Samples ?? Array.Empty<int?>());
            if (snapshot.NewestFirst.Length == 0)
            {
                summary.Text = L.T("本次运行尚未测过此节点。");
                samples.Text = "";
                return;
            }
            summary.Text = L.F($"{snapshot.NewestFirst.Length} 次 · {snapshot.Replied} 次响应 · {snapshot.NewestFirst.Length - snapshot.Replied} 次无响应");
            if (snapshot.Median is { } median)
                summary.Text += "\n" + L.F($"中位数 {median:0.#} ms · 范围 {snapshot.Minimum}–{snapshot.Maximum} ms");
            samples.Text = L.T("最新在前") + "\n" + string.Join("\n", snapshot.NewestFirst.Select((value, index) =>
                value is { } ms ? L.F($"{index + 1}. {ms} ms") : L.F($"{index + 1}. 无响应")));
        }

        var dialog = new ContentDialog
        {
            Title = L.T("测速记录"),
            Content = panel,
            CloseButtonText = L.T("关闭"),
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = root,
            RequestedTheme = RootGrid.ActualTheme,
        };
        chooser.SelectionChanged += (_, _) => Refresh();
        _nodeHistoryOpen = true;
        _refreshNodeHistory = Refresh;
        try
        {
            Refresh();
            await dialog.ShowAsync();
        }
        finally
        {
            _refreshNodeHistory = null;
            _nodeHistoryOpen = false;
            if (!_closed && !_shuttingDown && SubscriptionsPage.Visibility == Visibility.Visible && NodeHistoryButton.IsEnabled)
                NodeHistoryButton.Focus(FocusState.Programmatic);
        }
    }
}
