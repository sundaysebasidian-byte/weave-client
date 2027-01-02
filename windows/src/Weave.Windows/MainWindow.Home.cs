using System.Collections.Specialized;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>The home page's headline, exit capsule and chooser, and the small summaries other pages draw from the same state.</summary>
public sealed partial class MainWindow
{
    // ---------------------------------------------------------------- headline

    private static string HeroStateText(int state) => state switch
    {
        2 => L.T("已连接"),
        3 => L.T("网络待确认"),
        1 => L.T("正在连接"),
        _ => L.T("未连接"),
    };

    private void UpdateHeadline(int state, bool empty, string? stopping, string familyWarning, string? familyHelp)
    {
        HeroState.Text = stopping is not null ? L.T("正在断开") :
            state == 3 && _model.Health == ConnectionHealthState.Checking ? L.T("正在核验网络") : HeroStateText(state);
        var detail = stopping ?? state switch
        {
            1 => _model.Status,
            2 => "",
            3 => _model.Health switch
            {
                ConnectionHealthState.Checking => L.T("内核运行，正在核验连接。"),
                ConnectionHealthState.TunUnconfirmed => L.T("代理检测通过；Windows 选路未确认。"),
                _ => L.T("内核运行，检测站点未确认；其他网站仍可能可用。"),
            },
            _ => !_dataLoaded ? "" : RetryPending ? L.T("即将重新连接") : empty ? L.T("请先导入订阅") : L.T("准备就绪"),
        };
        HomeDetail.Text = detail;
        HomeDetail.Visibility = detail.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        UpdateHomeRecoveryAction(state, _model.Health, stopping is not null,
            !_closed && !_shuttingDown && !_busy && _model.IsConnected &&
            _model.ActiveConnection is not null && !_model.IsPreviewSession);
        UptimeValue.Visibility = stopping is null && state is 2 or 3 ? Visibility.Visible : Visibility.Collapsed;
        HomeWarning.Text = familyWarning;
        HomeWarning.Visibility = familyWarning.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        var healthHelp = state == 3 ? ConnectionHealth.Description(_model.Health) : "";
        var combinedHelp = string.Join("\n", new[] { healthHelp, familyHelp }.Where(text => !string.IsNullOrEmpty(text)));
        var heroHelp = combinedHelp.Length == 0 ? null : combinedHelp;
        if (!Equals(ToolTipService.GetToolTip(HeroState), heroHelp)) ToolTipService.SetToolTip(HeroState, heroHelp);
        if (AutomationProperties.GetHelpText(HeroState) != combinedHelp) AutomationProperties.SetHelpText(HeroState, combinedHelp);
        if (!Equals(ToolTipService.GetToolTip(HomeWarning), familyHelp)) ToolTipService.SetToolTip(HomeWarning, familyHelp);
        if (AutomationProperties.GetHelpText(HomeWarning) != (familyHelp ?? "")) AutomationProperties.SetHelpText(HomeWarning, familyHelp ?? "");
        HomeMetrics.Visibility = SessionRing.Visibility = state is 2 or 3 ? Visibility.Visible : Visibility.Collapsed;
    }

    // One local, explicit action while the existing connection needs attention.
    // It does not change routing, reconnect, or imply that a failed check proves
    // the user's network is unavailable.
    private void UpdateHomeRecoveryAction(int state, ConnectionHealthState health, bool stopping, bool canAct)
    {
        var text = !stopping && state == 3 ? health switch
        {
            ConnectionHealthState.TunUnconfirmed => L.T("检查系统代理"),
            ConnectionHealthState.ProxyUnconfirmed or ConnectionHealthState.Unchecked => L.T("重新检测网络"),
            _ => null,
        } : null;
        HomeRecoveryAction.Visibility = text is null ? Visibility.Collapsed : Visibility.Visible;
        HomeRecoveryAction.IsEnabled = text is not null && canAct;
        if (text is not null && !Equals(HomeRecoveryAction.Content, text))
            HomeRecoveryAction.Content = text;
    }

    private void HomeRecoveryAction_Click(object sender, RoutedEventArgs e)
    {
        // A queued old click must not attach to a disconnected or preview
        // session. The existing handlers capture a current diagnostic lease.
        if (_closed || _shuttingDown || _busy || !_model.IsConnected || _model.IsPreviewSession ||
            _model.ActiveConnection is null || _reconnectStopCancellation is not null) return;
        if (_model.Health == ConnectionHealthState.TunUnconfirmed) CheckWindowsProxy_Click(sender, e);
        else if (_model.Health is ConnectionHealthState.ProxyUnconfirmed or ConnectionHealthState.Unchecked)
            RecheckNetwork_Click(sender, e);
    }

    // One round button: start, cancel, stop, or import when there is nothing to connect to.
    private void UpdateConnectButton()
    {
        var connecting = _connectCancellation is not null || RetryPending;
        var import = !connecting && !_model.IsConnected && _reconnectStopCancellation is null && LibraryIsEmpty;
        var action = ReconnectStopAction ?? (connecting ? L.T("取消连接") : _model.IsConnected ? L.T("断开连接") : import ? L.T("导入订阅") : L.T("连接"));
        ConnectGlyph.Glyph = _reconnectStopCancellation is not null || connecting ? "\uE029" : _model.IsConnected ? "\uE02A" : import ? "\uE009" : "\uE00D";
        ConnectGlyph.FontSize = _model.IsConnected && !connecting && _reconnectStopCancellation is null ? 17 : 21;
        if (AutomationProperties.GetName(ConnectButton) == action) return;
        AutomationProperties.SetName(ConnectButton, action);
        ToolTipService.SetToolTip(ConnectButton, action);
    }

    private bool LibraryIsEmpty => _dataLoaded && _model.Subscriptions.Count == 0 && RoutingSelector.SelectedIndex != (int)RoutingMode.Direct;

    // ---------------------------------------------------------------- exit capsule and the default-exit card

    private void UpdateExitCapsule(DashboardExitView view, DashboardExitText exit)
    {
        var selection = view.Selection;
        var (name, source, glyph) = selection.Kind switch
        {
            DashboardExitKind.Fixed when selection.Node is { } node => (node.DisplayName, ProfileLine(selection), ""),
            DashboardExitKind.NamedGroup => (selection.ProfileName, L.F($"策略组 · {selection.NodeCount} 个节点"), "\uE00F"),
            DashboardExitKind.Automatic => (selection.SubsetMemberIds.Count>0 ? L.F($"自动组 · {selection.SubsetMemberIds.Count}") : L.T("自动选择"), ProfileLine(selection), "\uE00F"),
            DashboardExitKind.Empty => (L.T("导入订阅"), L.T("拖入链接、文件或二维码图片"), "\uE009"),
            DashboardExitKind.Direct => (exit.Title, "", "\uE013"),
            _ => (exit.Title, exit.Eyebrow, "\uE025"),
        };
        var region = glyph.Length == 0 && selection.Node is { } chosen ? NodeRegion.Code(chosen) : "";
        if (glyph.Length == 0 && region.Length == 0) glyph = "\uE015";
        ExitName.Text = DefaultExitName.Text = name;
        ExitSource.Text = source;
        ExitSource.Visibility = source.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        ExitRegion.Text = DefaultExitRegion.Text = region;
        ExitGlyph.Glyph = DefaultExitGlyph.Glyph = glyph.Length > 0 ? glyph : "\uE015";
        ExitGlyph.Visibility = DefaultExitGlyph.Visibility = glyph.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        DefaultExitLatency.Tested = exit.Latency.HasValue;
        DefaultExitLatency.Milliseconds = exit.Latency ?? 0;
        // The full applied identity and scope: a node's name can be longer than the capsule.
        var help = exit.ExitHelp ?? (source.Length > 0 ? name + "\n" + source : name);
        foreach (var button in new[] { ExitButton, DefaultExitButton })
        {
            if (!Equals(ToolTipService.GetToolTip(button), help)) ToolTipService.SetToolTip(button, help);
            var spoken = L.T("默认出口") + ", " + name;
            if (AutomationProperties.GetName(button) != spoken) AutomationProperties.SetName(button, spoken);
        }
        HeroMode.Text = RoutingModeNames[Math.Clamp(RoutingSelector.SelectedIndex, 0, 2)];
        var draftCapture = new ConnectionCapture(TunToggle.IsOn, SystemProxyToggle.IsOn);
        var shown = view.Selection.CaptureScope;
        TunnelLabel.Text = shown is { } capture ? L.T(capture.ShortKey) : L.T("接管待确认");
        ModeChip.IsEnabled = RoutingSelector.IsEnabled;
        TunnelChip.IsEnabled = TunToggle.IsEnabled && SystemProxyToggle.IsEnabled;
        var captureHelp = shown is { } current ? L.T(current.DetailKey) : L.T("无法确认本次接管方式");
        if (view.Source != DashboardExitSource.Draft && shown != draftCapture)
            captureHelp += "\n" + L.T("下次连接") + " · " + L.T(draftCapture.ScopeKey);
        ToolTipService.SetToolTip(TunnelChip, captureHelp);
    }

    private static string ProfileLine(DashboardExitSelection selection) =>
        selection.ProfileName.Length == 0 ? "" : selection.ProfileName + " · " + L.F($"{selection.NodeCount} 个节点");

    private static string[] RoutingModeNames => new[] { L.T("规则"), L.T("全局"), L.T("直连") };

    private void ModeChip_Click(object sender, RoutedEventArgs e)
    {
        if (!_initialized || _closed || !RoutingSelector.IsEnabled) return;
        ShowChoices(ModeChip, RoutingModeNames, RoutingSelector.SelectedIndex, index => RoutingSelector.SelectedIndex = index, () => RoutingSelector.IsEnabled);
    }

    private void TunnelChip_Click(object sender, RoutedEventArgs e)
    {
        if (!_initialized || _closed || !TunToggle.IsEnabled || !SystemProxyToggle.IsEnabled) return;
        var draft = new ConnectionCapture(TunToggle.IsOn, SystemProxyToggle.IsOn);
        ShowChoices(TunnelChip, Enumerable.Range(0, 4).Select(i => L.T(ConnectionCapture.FromIndex(i).ChoiceKey)).ToArray(),
            draft.Index, SelectCaptureMode, () => TunToggle.IsEnabled && SystemProxyToggle.IsEnabled,
            menu =>
            {
                if (_model.CaptureNetworkEvidence() is not { } lease || lease.Bundle is not { UseSystemProxy: false } endpoint) return;
                var copy = new MenuFlyoutItem { Text = L.T("复制本地代理入口") };
                copy.Click += (_, _) =>
                {
                    if (_closed || _shuttingDown || !_model.IsCurrentNetworkEvidence(lease)) return;
                    CopyText("127.0.0.1:" + endpoint.MixedPort.ToString(System.Globalization.CultureInfo.InvariantCulture), L.T("已复制本地代理入口"));
                };
                menu.Items.Add(new MenuFlyoutSeparator()); menu.Items.Add(copy);
            });
    }

    private void SelectCaptureMode(int index)
    {
        var choice = ConnectionCapture.FromIndex(index);
        TunToggle.IsOn = choice.Tun;
        SystemProxyToggle.IsOn = choice.SystemProxy;
    }

    private void ShowChoices(Button anchor, string[] labels, int current, Action<int> choose, Func<bool> allowed, Action<MenuFlyout>? append = null)
    {
        var menu = new MenuFlyout { Placement = FlyoutPlacementMode.Top };
        for (var i = 0; i < labels.Length; i++)
        {
            var index = i;
            // Standard single-action MenuFlyoutItem exposes Invoke; the prior
            // radio peer exposed Toggle but no Invoke/clickable point. A visual
            // check and selected state in accessibility help mark the same choice.
            var item = new MenuFlyoutItem { Text = labels[i] };
            if (i == current)
            {
                item.Icon = new FontIcon { Glyph = "\uE73E", FontFamily = new FontFamily("Segoe MDL2 Assets") };
                AutomationProperties.SetHelpText(item, L.T("当前选择"));
            }
            item.Click += (_, _) => { if (!_closed && !_shuttingDown && allowed()) choose(index); };
            menu.Items.Add(item);
        }
        append?.Invoke(menu);
        menu.ShowAt(anchor);
    }

    // ---------------------------------------------------------------- exit chooser

    private bool _exitChooserOpen;
    private string _exitQuery = "";
    private NodeRow[] _quickRows = [], _rankedQuickRows = [];

    private void ExitButton_Click(object sender, RoutedEventArgs e)
    {
        if (!_initialized || _closed || _shuttingDown || !_dataLoaded || sender is not Button anchor) return;
        if (LibraryIsEmpty || _model.Subscriptions.Count == 0)
        {
            NavigateTo("1");
            SetImportOpen(true);
            return;
        }
        ExitFlyout.ShowAt(anchor, new FlyoutShowOptions
        {
            Placement = ReferenceEquals(anchor, ExitButton) ? FlyoutPlacementMode.TopEdgeAlignedLeft : FlyoutPlacementMode.Bottom,
        });
    }

    private void ExitFlyout_Opening(object sender, object e)
    {
        _exitQuery = ExitSearchBox.Text = "";
        _exitChooserOpen = true;
        RefreshQuickNodes();
        DispatcherQueue.TryEnqueue(() =>
        {
            if (!_closed && _exitChooserOpen && QuickNodes.SelectedItem is { } selected) QuickNodes.ScrollIntoView(selected);
        });
    }

    private void ExitFlyout_Closed()
    {
        // Rows and their ranking belong to one opening; a closed chooser costs nothing while nodes are being tested.
        _exitChooserOpen = false;
        _quickRows = _rankedQuickRows = [];
        _quickRowsProfile = null;
        var previous = _syncingQuick;
        _syncingQuick = true;
        try { QuickNodes.ItemsSource = null; }
        finally { _syncingQuick = previous; }
    }

    private void ExitSearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (!_exitChooserOpen) return;
        var query = ExitSearchBox.Text.Trim();
        if (query == _exitQuery) return;
        _exitQuery = query;
        RefreshQuickNodes(filterOnly: true);
    }

    private void ExitSubscriptions_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_syncingQuick || !CanChooseExit || ExitSubscriptions.SelectedItem is not SubscriptionRecord record ||
            !_model.IsCurrentProfileReference(record)) return;
        ClearNamedDefaultForExplicitChoice();
        if(!ReferenceEquals(SubscriptionComboBox.SelectedItem,record))SubscriptionComboBox.SelectedItem=record;
        else {UpdateDashboard();MarkSettingsDirty();}
    }

    private void RefreshQuickNodes(bool filterOnly = false)
    {
        if (!_initialized || !_exitChooserOpen) return;
        var previous = _syncingQuick;
        _syncingQuick = true;
        try
        {
            var record = SubscriptionComboBox.SelectedItem as SubscriptionRecord;
            if (!ReferenceEquals(ExitSubscriptions.SelectedItem, record)) ExitSubscriptions.SelectedItem = record;
            if (record is null)
            {
                _quickRows = _rankedQuickRows = [];
                _quickRowsProfile = null;
                QuickNodes.ItemsSource = null;
                ExitSearchEmpty.Visibility = Visibility.Collapsed;
                return;
            }
            if (!filterOnly || !ReferenceEquals(_quickRowsProfile, record))
            {
                var history = _history.For(record);
                var rows = new NodeRow[record.Nodes.Count];
                for (var i = 0; i < rows.Length; i++)
                    rows[i] = RowFor(record.Nodes[i], history, i < _quickRows.Length ? _quickRows[i] : null);
                _quickRows = rows;
                _quickRowsProfile = record;
                _rankedQuickRows = NodeTableOrdering.Rank(rows, NodeTableOrder.Latency, row => row.Node!, row => row.Tested, row => row.Delay);
            }
            var list = new List<NodeRow>();
            if (_exitQuery.Length == 0)
            {
                list.EnsureCapacity(_rankedQuickRows.Length + 1);
                list.Add(QuickNodes.ItemsSource is List<NodeRow> { Count: > 0 } old && old[0].IsAuto ? old[0] : new NodeRow(null, isAuto: true));
                list.AddRange(_rankedQuickRows);
            }
            else
            {
                foreach (var row in _rankedQuickRows)
                    if (NodeProbePlan.MatchesFilter(row.Node!, row.Region, "*", _exitQuery)) list.Add(row);
            }
            if (QuickNodes.ItemsSource is not List<NodeRow> shown || !list.SequenceEqual(shown)) QuickNodes.ItemsSource = list;
            ExitSearchEmpty.Visibility = list.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        }
        finally { _syncingQuick = previous; }
        SyncQuickSelection();
    }

    // ---------------------------------------------------------------- routing, settings and privacy summaries

    private bool _routeSearchOpen;

    private void SearchRoutes_Click(object sender, RoutedEventArgs e)
    {
        if (!_initialized || !_dataLoaded || _closed) return;
        _routeSearchOpen = !_routeSearchOpen;
        if (!_routeSearchOpen) SavedRouteSearchBox.Text = "";
        ApplySavedRouteSearch();
        if (_routeSearchOpen) SavedRouteSearchBox.Focus(FocusState.Programmatic);
    }

    private void AddRouteRule_Click(object sender, RoutedEventArgs e)
    {
        if (!_initialized || _closed) return;
        RouteEditor.IsExpanded = !RouteEditor.IsExpanded;
        if (!RouteEditor.IsExpanded) return;
        RoutesPanel.UpdateLayout();
        ProcessNameBox.Focus(FocusState.Programmatic);
    }

    private void CloseRouteEditor_Click(object sender, RoutedEventArgs e)
    {
        RouteEditor.IsExpanded = false;
        AddRouteRuleButton.Focus(FocusState.Programmatic);
    }

    // "Choose program" under a column opens the form with that column's exit already set.
    private void AddProgram_Click(object sender, RoutedEventArgs e)
    {
        if (!_initialized || _closed || _busy || sender is not Button { Tag: string column } || !int.TryParse(column, out var mode)) return;
        if (mode != 0 || RouteTargetModeComboBox.SelectedIndex is not (0 or 1)) RouteTargetModeComboBox.SelectedIndex = mode;
        RouteEditor.IsExpanded = true;
        ChooseExecutable_Click(sender, e);
    }

    private void ToggleDomainRules_Click(object sender, RoutedEventArgs e)
    {
        DomainRulesExpander.IsExpanded = !DomainRulesExpander.IsExpanded;
        if (!DomainRulesExpander.IsExpanded) return;
        RoutesPanel.UpdateLayout();
        DomainRulesExpander.StartBringIntoView(new BringIntoViewOptions { AnimationDesired = PageMotion.AnimationsAllowed });
    }

    private void UpdateRouteStrands()
    {
        // The threads only make sense above columns that stand side by side.
        var beside = RouteColumns.ActualWidth <= 0 || RouteColumns.ActualWidth >= RouteColumns.MinColumnWidth * 3 + RouteColumns.ColumnSpacing * 2;
        Strands.Height = beside ? 58 : 14;
        Strands.Opacity = beside ? 1 : 0;
        int Count(params RouteKind[] kinds) => _model.AppRoutes.Count(route => kinds.Contains(route.Target.Kind));
        Strands.Show((Count(RouteKind.Automatic, RouteKind.FixedNode, RouteKind.NamedGroup), ThemeBrush("WeaveAccentBrush")),
            (Count(RouteKind.Direct), ThemeBrush("WeaveSuccessBrush")), (Count(RouteKind.Block), ThemeBrush("WeaveDangerBrush")));
    }

    private void UpdateSettingDetails()
    {
        if (!_initialized) return;
        ManualWindowsUpdateButton.Detail = typeof(MainWindow).Assembly.GetName().Version?.ToString(3) ?? "";
        ChainRow.Detail = ChainToggle.IsOn ? L.T("开启") : L.T("关闭");
        CustomDnsBox.Visibility = DnsSelector.SelectedIndex == (int)DnsProfile.Custom ? Visibility.Visible : Visibility.Collapsed;
        BootstrapDnsRow.Detail = L.T(DnsBootstrap.LabelKey(_bootstrapProfile));
        UpdateDefaultGroupDetail();
    }

    private async void OpenPrivacyBoundaries_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || RootGrid.XamlRoot is null) return;
        var text = (UiText)Application.Current.Resources["UiText"];
        var content = new StackPanel { Spacing = 14 };
        foreach (var line in new[] { text.SubscriptionsAreEncryptedWithWindowsDPAPIEncrypted, text.NetworkSettingsApplyOnTheNextConnection, text.TrayCloseNotice })
            content.Children.Add(new TextBlock { Text = line, TextWrapping = TextWrapping.Wrap });
        var dialog = new ContentDialog
        {
            Title = L.T("隐私边界"), Content = new ScrollViewer { Content = content }, CloseButtonText = L.T("关闭面板"), DefaultButton = ContentDialogButton.Close,
            XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
        };
        try { await dialog.ShowAsync(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { System.Diagnostics.Debug.WriteLine("Privacy note unavailable: " + error.GetType().Name); }
    }

    private INotifyCollectionChanged? _evidenceRows;

    private void ObserveEvidence() => DiagnosticResults.RegisterPropertyChangedCallback(ItemsControl.ItemsSourceProperty, (_, _) =>
    {
        if (_evidenceRows is not null) _evidenceRows.CollectionChanged -= EvidenceRowsChanged;
        _evidenceRows = DiagnosticResults.ItemsSource as INotifyCollectionChanged;
        if (_evidenceRows is not null) _evidenceRows.CollectionChanged += EvidenceRowsChanged;
        UpdateEvidence();
    });

    private void EvidenceRowsChanged(object? sender, NotifyCollectionChangedEventArgs e) => UpdateEvidence();

    private void UpdateEvidence()
    {
        var rows = (DiagnosticResults.ItemsSource as IEnumerable<ProbeResult>)?.ToArray() ?? Array.Empty<ProbeResult>();
        var verified = rows.Count(row => row.Evidence == ProbeEvidence.Verified);
        // A stopped run leaves rows pending for good, so only a running one keeps the thread moving.
        var state = rows.Length == 0 ? StrandState.Idle
            : _diagnosticsCancellation is not null && rows.Any(row => row.Pending) ? StrandState.Weaving
            : verified == rows.Length ? StrandState.Connected : StrandState.Unconfirmed;
        EvidenceHeadline.Text = L.T(state switch
        {
            StrandState.Idle => "尚未检测", StrandState.Weaving => "正在检测", StrandState.Connected => "检测通过", _ => "需要复核",
        });
        EvidenceCount.Text = L.F($"已确认 {verified} / {rows.Length} 项");
        EvidenceCount.Visibility = DiagnosticResults.Visibility = rows.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        if (state != _evidenceState) EvidenceStrand.Show(_evidenceState = state, animate: rows.Length > 0);
    }

    private StrandState _evidenceState = StrandState.Idle;
}
