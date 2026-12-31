using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Weave.Windows.Core;
using WinPoint = global::Windows.Foundation.Point;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _activatingLibraryExit;
    private bool _syncingLibraryActions;
    private sealed record NodeMenuContext(NodeExitTarget Target);
    private NodeMenuContext? _nodeMenuContext;
    private MenuFlyout? _activeNodeMenu;

    private bool CanChooseExit => _initialized && _dataLoaded && !_closed && !_shuttingDown &&
        _replacingChoices is null && _model.LibraryViewUsable;

    private static bool ExitModifierDown(global::Windows.System.VirtualKey key) =>
        (global::Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(key) &
            global::Windows.UI.Core.CoreVirtualKeyStates.Down) != 0;

    private static bool ManagementModifierDown() =>
        ExitModifierDown(global::Windows.System.VirtualKey.Control) || ExitModifierDown(global::Windows.System.VirtualKey.Shift);

    private void ActivateLibraryExit(SubscriptionRecord record)
    {
        if (!CanChooseExit || _page != "1" || _applyingSubscriptionSearch || _syncingLibraryActions ||
            !_model.IsCurrentProfileReference(record) || !SubscriptionListView.Items.Contains(record)) return;
        ClearNamedDefaultForExplicitChoice();
        _activatingLibraryExit = true;
        try
        {
            if (!ReferenceEquals(SubscriptionComboBox.SelectedItem, record)) SubscriptionComboBox.SelectedItem = record;
            if (ReferenceEquals(SubscriptionComboBox.SelectedItem, record) && !ReferenceEquals(_shownProfile, record))
                ShowNodes(record);
        }
        finally { _activatingLibraryExit = false; }
        UpdateSubscriptionSearchLabels();
    }

    // WinUI ItemClick can precede SelectionChanged. Only an explicit
    // unmodified item activation chooses an exit; management selection does not.
    private void SubscriptionListView_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (!ManagementModifierDown() && e.ClickedItem is SubscriptionRecord record) ActivateLibraryExit(record);
    }

    private void SubscriptionListView_RightTapped(object sender, RightTappedRoutedEventArgs e)
    {
        if (!CanChooseExit || _page != "1" || (e.OriginalSource as FrameworkElement)?.DataContext is not SubscriptionRecord record ||
            !_model.IsCurrentProfileReference(record) || !SubscriptionListView.Items.Contains(record)) return;
        var previous = _syncingLibraryActions;
        _syncingLibraryActions = true;
        try
        {
            // Preserve the entire explicit management batch when right-clicking
            // a selected row; otherwise select only the management target.
            if (!SubscriptionListView.SelectedItems.Contains(record))
            {
                SubscriptionListView.SelectedItems.Clear();
                SubscriptionListView.SelectedItems.Add(record);
            }
        }
        finally { _syncingLibraryActions = previous; }
        UpdateSubscriptionSearchLabels();
        LibraryMenu.ShowAt(SubscriptionListView, new FlyoutShowOptions { Position = e.GetPosition(SubscriptionListView) });
        e.Handled = true;
    }

    private void SubscriptionListView_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == global::Windows.System.VirtualKey.Enter && !ManagementModifierDown() &&
            SubscriptionListView.SelectedItems.Count == 1 && SubscriptionListView.SelectedItem is SubscriptionRecord record)
        {
            e.Handled = true;
            ActivateLibraryExit(record);
        }
        else if (e.Key == global::Windows.System.VirtualKey.Delete)
        {
            e.Handled = true;
            DeleteSelectedSubscriptions_Click(sender, e);
        }
    }

    private void UpdateConfiguredNodeHint()
    {
        if (!_initialized || _closed || _shuttingDown) return;
        var profile = SubscriptionComboBox.SelectedItem as SubscriptionRecord;
        var node = NodeComboBox.SelectedItem as ProxyNode;
        // The table marks the chosen node and the capsule names it. Only what neither can show needs a line here.
        var unavailable = _missingFixedNodeId is not null || node is not null && profile is not null && !NodeExitTarget.IsCurrentNode(profile, node);
        var shown = _dataLoaded && ReferenceEquals(_shownProfile, profile) && NodeExitTarget.IsCurrentProfile(profile, _model.Subscriptions) &&
            (unavailable || RoutingSelector.SelectedIndex == (int)RoutingMode.Direct);
        NodeConfiguredExitText.Visibility = shown ? Visibility.Visible : Visibility.Collapsed;
        if (!shown) { NodeConfiguredExitText.Text = ""; return; }
        var configured = NodeExitTarget.IsCurrentNode(profile!, node) ? node!.DisplayName
            : _missingFixedNodeId is not null || node is not null ? L.T("原固定出口不可用，请重新选择") : L.T("自动选择 · 最低延迟");
        var text = RoutingSelector.SelectedIndex == (int)RoutingMode.Direct
            ? L.F($"默认代理出口（直连时不使用）：{configured}")
            : L.F($"默认代理出口：{configured}");
        if (NodeConfiguredExitText.Text != text) NodeConfiguredExitText.Text = text;
    }

    private void SyncVisibleNodeExit()
    {
        if (!_initialized || SubscriptionNodesList.ItemsSource is not NodeRow[] rows) { UpdateConfiguredNodeHint(); return; }
        var profile = SubscriptionComboBox.SelectedItem as SubscriptionRecord;
        var node = NodeComboBox.SelectedItem as ProxyNode;
        var selected = ReferenceEquals(_shownProfile, profile) && node is not null
            ? rows.FirstOrDefault(row => ReferenceEquals(row.Node, node)) : null;
        if (!ReferenceEquals(SubscriptionNodesList.SelectedItem, selected)) SubscriptionNodesList.SelectedItem = selected;
        UpdateConfiguredNodeHint();
    }

    // Passive highlight or row virtualization never edits the connection draft.
    private void NodeList_SelectionChanged(object sender, SelectionChangedEventArgs e) => UpdateConfiguredNodeHint();

    private NodeExitTarget? CaptureVisibleNode(NodeRow row)
    {
        if (!CanChooseExit || _page != "1" || row.Node is not { } node || _shownProfile is not { } profile ||
            SubscriptionNodesList.ItemsSource is not NodeRow[] rows || !rows.Contains(row)) return null;
        var target = new NodeExitTarget(profile, node);
        return TargetStillCurrent(target) ? target : null;
    }

    private bool TargetStillCurrent(NodeExitTarget target) => CanChooseExit && _page == "1" &&
        SubscriptionNodesList.ItemsSource is NodeRow[] rows &&
        target.IsCurrent(SubscriptionComboBox.SelectedItem as SubscriptionRecord, _shownProfile,
            _model.Subscriptions, rows.Select(row => row.Node));

    private bool SetExactNodeExit(NodeExitTarget target)
    {

        if (!TargetStillCurrent(target)) return false;
        ClearNamedDefaultForExplicitChoice();
        if (!ReferenceEquals(NodeComboBox.SelectedItem, target.Node)) NodeComboBox.SelectedItem = target.Node;
        if (!ReferenceEquals(NodeComboBox.SelectedItem, target.Node)) return false;
        // Choosing an already selected exact node is still intentional, but
        // must not invent a second change to the draft.
        SyncVisibleNodeExit();
        return true;
    }

    private void NodeList_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (!ManagementModifierDown() && e.ClickedItem is NodeRow row && CaptureVisibleNode(row) is { } target)
            SetExactNodeExit(target);
    }

    private void NodeList_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (SubscriptionNodesList.SelectedItem is not NodeRow row) return;
        if (e.Key == global::Windows.System.VirtualKey.Enter && !ManagementModifierDown())
        {
            e.Handled = true;
            if (CaptureVisibleNode(row) is { } target) SetExactNodeExit(target);
        }
        else if (e.Key == global::Windows.System.VirtualKey.Application ||
            e.Key == global::Windows.System.VirtualKey.F10 && ExitModifierDown(global::Windows.System.VirtualKey.Shift))
        {
            if (ShowNodeContextMenu(row, null)) e.Handled = true;
        }
    }

    private void NodeList_RightTapped(object sender, RightTappedRoutedEventArgs e)
    {
        if ((e.OriginalSource as FrameworkElement)?.DataContext is NodeRow row &&
            ShowNodeContextMenu(row, e.GetPosition(SubscriptionNodesList))) e.Handled = true;
    }

    private void RetireNodeContextMenu()
    {
        var menu = _activeNodeMenu;
        _activeNodeMenu = null;
        _nodeMenuContext = null; // revoke before native Hide/reentrancy
        if (menu is null) return;
        try { menu.Hide(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { System.Diagnostics.Debug.WriteLine("Node menu close unavailable: " + error.GetType().Name); }
    }

    private void RetireNodeContextIfChanged()
    {
        if (_nodeMenuContext is { } owner && !TargetStillCurrent(owner.Target)) RetireNodeContextMenu();
    }

    private static FontIcon MenuIcon(string glyph) => new() { Glyph = glyph,
        FontFamily = (Microsoft.UI.Xaml.Media.FontFamily)Application.Current.Resources["WeaveIconFont"] };

    private bool ShowNodeContextMenu(NodeRow row, WinPoint? position)
    {
        if (CaptureVisibleNode(row) is not { } target) return false;
        // Each open owns fresh menu items and an immutable exact target.
        // No selecting the node on opening/copying; no mutable SelectedItem
        // lookup or tag shared with a replacement menu.
        var owner = new NodeMenuContext(target);
        var menu = new MenuFlyout();
        var set = new MenuFlyoutItem { Text = L.T("设为出口"), Tag = owner, Icon = MenuIcon("\uE00C") };
        var copy = new MenuFlyoutItem { Text = L.T("复制名称"), Tag = owner, Icon = MenuIcon("\uE018") };
        var share = new MenuFlyoutItem { Text = L.T("分享节点"), Tag = owner, Icon = MenuIcon("\uE020") };
        set.Click += SetAsExit_Click;
        copy.Click += CopyNodeName_Click;
        share.Click += ShareNode_Click;
        menu.Items.Add(set);
        menu.Items.Add(copy);
        menu.Items.Add(share);
        menu.Closed += (_, _) =>
        {
            // Allow the click from this native closing interaction to finish.
            // A dismissed menu is retired on the next UI dispatch, and this
            // callback cannot clear a newer menu owner.
            DispatcherQueue.TryEnqueue(() =>
            {
                if (ReferenceEquals(_activeNodeMenu, menu))
                {
                    _activeNodeMenu = null;
                    if (ReferenceEquals(_nodeMenuContext, owner)) _nodeMenuContext = null;
                }
            });
        };
        try
        {
            RetireNodeContextMenu();
            _activeNodeMenu = menu;
            _nodeMenuContext = owner;
            if (position is WinPoint point) menu.ShowAt(SubscriptionNodesList, new FlyoutShowOptions { Position = point });
            else menu.ShowAt(SubscriptionNodesList);
            return true;
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            if (ReferenceEquals(_activeNodeMenu, menu)) { _activeNodeMenu = null; _nodeMenuContext = null; }
            if (!_closed && !_shuttingDown) MessageText.Text = L.T("无法打开节点菜单，请重试。");
            return false;
        }
    }

    private NodeExitTarget? ConsumeNodeMenuTarget(object sender)
    {
        if (sender is not MenuFlyoutItem { Tag: NodeMenuContext context } || !ReferenceEquals(_nodeMenuContext, context)) return null;
        _nodeMenuContext = null;
        if (TargetStillCurrent(context.Target)) return context.Target;
        if (!_closed && !_shuttingDown) MessageText.Text = L.T("节点或订阅已变化，请重新打开菜单。");
        return null;
    }

    private void SetAsExit_Click(object sender, RoutedEventArgs e)
    {
        if (ConsumeNodeMenuTarget(sender) is not { } target || !SetExactNodeExit(target)) return;
        MessageText.Text = RoutingSelector.SelectedIndex == (int)RoutingMode.Direct
            ? L.F($"默认代理出口已设为 {target.Node.DisplayName}。直连模式不使用代理节点。")
            : L.F($"出口已设为 {target.Node.DisplayName}；重新连接后生效");
    }

    private void CopyNodeName_Click(object sender, RoutedEventArgs e)
    {
        if (ConsumeNodeMenuTarget(sender) is { } target) CopyText(target.Node.DisplayName, L.T("已复制"));
    }

    private async void ShareNode_Click(object sender, RoutedEventArgs e)
    {
        if (ConsumeNodeMenuTarget(sender) is not { } target || RootGrid.XamlRoot is null) return;
        try
        {
            if (ShareLinkWriter.Write(target.Profile, target.Node) is not { } link)
            {
                Toast(L.T("这个节点的设置无法写成通用链接，可以改用导出或同步到手机。"), MessageKind.Info);
                return;
            }
            var panel = new StackPanel { Spacing = 12 };
            try
            {
                panel.Children.Add(new Border { CornerRadius = new(16), Padding = new(8), HorizontalAlignment = HorizontalAlignment.Center,
                    Background = new Microsoft.UI.Xaml.Media.SolidColorBrush(Microsoft.UI.Colors.White),
                    Child = new Image { Width = 240, Height = 240, Source = await QrTransfer.RenderAsync(link) } });
            }
            catch (ZXing.WriterException) { /* Longer than a QR code can hold; the link still works. */ }
            panel.Children.Add(new TextBlock { Text = L.T("含节点密钥，只发给信任的人。"), TextWrapping = TextWrapping.Wrap, HorizontalAlignment = HorizontalAlignment.Center });
            if (_closed || _shuttingDown) return;
            var dialog = new ContentDialog { Title = target.Node.DisplayName, Content = panel, PrimaryButtonText = L.T("复制链接"), CloseButtonText = L.T("关闭面板"),
                DefaultButton = ContentDialogButton.Primary, XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme };
            if (await dialog.ShowAsync() == ContentDialogResult.Primary) CopyText(link, L.T("已复制"));
        }
        catch (Exception error) when (error is InvalidOperationException or InvalidDataException or System.Runtime.InteropServices.COMException)
        { if (!_closed && !_shuttingDown) Toast(L.T("无法打开分享，请先关闭当前面板。"), MessageKind.Warning); }
    }

    private void QuickNodes_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_syncingQuick || !CanChooseExit || !_exitChooserOpen || QuickNodes.SelectedItem is not NodeRow row ||
            QuickNodes.ItemsSource is not List<NodeRow> rows || !rows.Contains(row) ||
            SubscriptionComboBox.SelectedItem is not SubscriptionRecord profile || !NodeExitTarget.IsCurrentProfile(profile, _model.Subscriptions)) return;
        if (!row.IsAuto && !NodeExitTarget.IsCurrentNode(profile, row.Node)) return;
        ClearNamedDefaultForExplicitChoice();
        _missingFixedNodeId = null;
        NodeComboBox.PlaceholderText = L.T("自动选择 · 最低延迟");
        var target = row.IsAuto ? null : row.Node;
        if (!ReferenceEquals(NodeComboBox.SelectedItem, target)) NodeComboBox.SelectedItem = target;
        else { SyncVisibleNodeExit(); UpdateDashboard(); MarkSettingsDirty(); }
        ExitFlyout.Hide();
    }
}
