using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _connectionsOpen;

    private bool _eventsOpen;
    private async void OpenSessionEvents_Click(object sender, RoutedEventArgs e)
    {
        if (_eventsOpen || _connectionsOpen) return;
        _eventsOpen = true;
        try
        {
            var status = new TextBlock { TextWrapping = TextWrapping.Wrap };
            var list = new ListView { SelectionMode = ListViewSelectionMode.None, MinWidth = 265, MaxHeight = 360 };
            var refresh = new Button { Content = L.T("刷新") };
            var clear = new Button { Content = L.T("清除记录") };
            var controls = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            controls.Children.Add(refresh); controls.Children.Add(clear);
            var body = new StackPanel { Spacing = 10 };
            body.Children.Add(controls); body.Children.Add(status); body.Children.Add(list);
            void Render()
            {
                list.Items.Clear();
                foreach (var row in _model.SessionEvents.Latest())
                    list.Items.Add($"{row.At.ToLocalTime():HH:mm:ss}    {L.T(row.MessageKey)}");
                status.Text = list.Items.Count == 0 ? L.T("暂无会话事件") : L.T("仅保留本次运行的连接状态，不记录访问目标。");
                clear.IsEnabled = list.Items.Count != 0;
            }
            refresh.Click += (_, _) => Render();
            clear.Click += (_, _) => { _model.SessionEvents.Clear(); Render(); };
            Render();
            var dialog = new ContentDialog { Title = L.T("连接事件"), XamlRoot = RootGrid.XamlRoot,
                RequestedTheme = RootGrid.ActualTheme, Content = body, CloseButtonText = L.T("关闭面板") };
            await dialog.ShowAsync();
        }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
        { if (!_closed) MessageText.Text = L.T("请先关闭当前面板，再查看连接"); }
        finally { _eventsOpen = false; }
    }

    // Called by the Connections entry. Fetch only while this sheet is open and at the
    // user's request: inspection does not log destinations or introduce a polling timer.
    private async void OpenConnections_Click(object sender, RoutedEventArgs e)
    {
        if (_connectionsOpen || _eventsOpen) return;
        if (_model.ActiveConnection is not { } session || !_model.IsConnected || _model.IsPreviewSession)
        { MessageText.Text = L.T("请先连接，再查看活动连接"); return; }
        _connectionsOpen = true;
        using var life = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        var token = life.Token;
        try
        {
            var status = new TextBlock { TextWrapping = TextWrapping.Wrap };
            var list = new ListView { SelectionMode = ListViewSelectionMode.Single, MaxHeight = 370, MinWidth = 280,
                HorizontalContentAlignment = HorizontalAlignment.Stretch };
            var refresh = new Button { Content = L.T("刷新") };
            var connectionsTab = new SelectorBarItem { Text = L.T("连接列表") };
            var appsTab = new SelectorBarItem { Text = L.T("应用流量") };
            var tabs = new SelectorBar();
            tabs.Items.Add(connectionsTab); tabs.Items.Add(appsTab); tabs.SelectedItem = connectionsTab;
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(tabs, L.T("连接视图"));
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(tabs, "ConnectionInspectorViews");
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(connectionsTab, "LiveConnectionsView");
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(appsTab, "ObservedAppTrafficView");
            var appList = new ListView { SelectionMode = ListViewSelectionMode.Single, MaxHeight = 270, MinWidth = 250,
                HorizontalContentAlignment = HorizontalAlignment.Stretch, Visibility = Visibility.Collapsed };
            var filter = new TextBox { PlaceholderText = L.T("筛选目标、协议或规则"), MaxLength = 128 };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(filter, L.T("筛选活动连接"));
            var sort = new ComboBox
            {
                ItemsSource = new[] { L.T("排序：默认顺序"), L.T("排序：总字节"), L.T("排序：下载字节"), L.T("排序：上传字节") },
                SelectedIndex = 0, HorizontalAlignment = HorizontalAlignment.Stretch,
            };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(sort, L.T("排序活动连接"));
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(sort, "ConnectionInspectorSort");
            var connectionFilters = new ResponsiveGrid { MinColumnWidth = 166, RowSpacing = 8, ColumnSpacing = 8 };
            connectionFilters.Children.Add(filter); connectionFilters.Children.Add(sort);
            var protocolSelector = new SelectorBar();
            foreach (var label in new[] { L.T("全部"), "TCP", "UDP", L.T("未知协议") })
                protocolSelector.Items.Add(new SelectorBarItem { Text = label });
            protocolSelector.SelectedItem = protocolSelector.Items[0];
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(protocolSelector, L.T("按连接协议筛选"));
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(protocolSelector, "ConnectionInspectorProtocol");
            var protocolPanel = new StackPanel();
            protocolPanel.Children.Add(protocolSelector);
            var appFilter = new TextBox { PlaceholderText = L.T("按应用名称筛选"), MaxLength = 128, Visibility = Visibility.Collapsed };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(appFilter, appFilter.PlaceholderText);
            var showApps = false;
            var closeOne = new Button { Content = L.T("结束选中连接"), IsEnabled = false };
            var controls = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            var draftWarning = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(draftWarning, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
            var draftRule = new Button { Content = L.T("起草分流规则"), IsEnabled = false, Visibility = Visibility.Collapsed };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(draftRule, "DraftObservedAppRoute");
            controls.Children.Add(refresh); controls.Children.Add(closeOne); controls.Children.Add(draftRule);
            var body = new StackPanel { Spacing = 12 };
            body.Children.Add(tabs); body.Children.Add(connectionFilters); body.Children.Add(protocolPanel); body.Children.Add(appFilter); body.Children.Add(controls); body.Children.Add(draftWarning); body.Children.Add(status); body.Children.Add(list); body.Children.Add(appList);
            var dialog = new ContentDialog { Title = L.T("活动连接"), XamlRoot = RootGrid.XamlRoot,
                RequestedTheme = RootGrid.ActualTheme, Content = body, CloseButtonText = L.T("关闭面板"),
                DefaultButton = ContentDialogButton.Close };
            var busy = false;
            ConnectionSnapshot? current = null;
            var cached = new List<(LiveConnection Model, Lazy<ListViewItem> View)>();
            (LiveConnection Model, Lazy<ListViewItem> View)[] ordered = [];
            var order = LiveConnectionOrder.Default;
            var protocol = LiveConnectionProtocol.All;
            LiveConnectionProtocol? lastProtocol = null;
            bool hasUnknownCounters = false;
            var selectionEpoch = new ConnectionSelectionEpoch();
            var appRows = new List<(ActiveAppBytes Model, ListViewItem View)>();
            string? lastTerm = null, lastAppTerm = null;
            string sampleVolume = "";
            string? pendingApp = null, confirmedDraft = null, selectedForRoute = null, replacedDraft = null;
            void ResetDraftAction()
            {
                pendingApp = confirmedDraft = null;
                draftWarning.Visibility = Visibility.Collapsed;
                if (!_dataLoaded || !_model.LibraryViewUsable)
                {
                    draftRule.Content = L.T("起草分流规则");
                    draftRule.IsEnabled = false;
                    return;
                }
                var name = (appList.SelectedItem as ListViewItem)?.Tag as string;
                var state = ObservedRouteDraft.Assess(name, ProcessNameBox.Text, _model.AppRoutes);
                draftRule.Content = L.T(state == ObservedRouteDraftState.AlreadySaved ? "已有分流规则" : "起草分流规则");
                draftRule.IsEnabled = !busy && current is not null && showApps && ReferenceEquals(_model.ActiveConnection, session)
                    && state is ObservedRouteDraftState.Ready or ObservedRouteDraftState.ConfirmReplacement;
            }
            appList.SelectionChanged += (_, _) => ResetDraftAction();
            void FilterApps()
            {
                if (current is null || !showApps || token.IsCancellationRequested) return;
                string term = appFilter.Text.Trim();
                if (string.Equals(term, lastAppTerm, StringComparison.OrdinalIgnoreCase)) return;
                lastAppTerm = term;
                string unknown = L.T("未识别应用");
                OrderedFilter.Apply(appRows, appList.Items, model => model.MatchesInspectorFilter(term, unknown),
                    view => { if (view.IsSelected) view.IsSelected = false; });
                ResetDraftAction();
                status.Text = FormatObservedAppSummary(current, sampleVolume, term.Length == 0 ? null : appList.Items.Count);
            }
            appFilter.TextChanged += (_, _) => FilterApps();
            void FilterRows()
            {
                if (current is null || showApps || token.IsCancellationRequested) return;
                string term = filter.Text.Trim();
                if (string.Equals(term, lastTerm, StringComparison.OrdinalIgnoreCase) && lastProtocol == protocol) return;
                lastTerm = term;
                lastProtocol = protocol;
                try
                {
                    OrderedFilter.ApplyLazy(ordered, list.Items, model => model.MatchesInspectorFilter(term) && model.MatchesInspectorProtocol(protocol), view =>
                    {
                        // A detached ListViewItem can retain IsSelected and reselect itself when it returns.
                        if (view.IsSelected) view.IsSelected = false;
                    });
                }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                {
                    // A deferred view can fail during a filter event, outside the read's
                    // error handler. No partial snapshot may leave an actionable old row.
                    current = null; lastTerm = null; lastProtocol = null; hasUnknownCounters = false;
                    closeOne.IsEnabled = false; cached.Clear(); ordered = [];
                    if (!token.IsCancellationRequested)
                    {
                        list.SelectedItem = null; list.Items.Clear();
                        status.Text = L.T("无法读取连接。请确认仍已连接，并使用与客户端配套的服务。");
                    }
                    return;
                }
                if (list.SelectedItem is ListViewItem selected && !list.Items.Contains(selected)) list.SelectedItem = null;
                UpdateCloseAction();
                status.Text = FormatInspectorSummary(current, term.Length == 0 && protocol == LiveConnectionProtocol.All ? null : list.Items.Count);
                if (hasUnknownCounters)
                    status.Text += "\n" + L.T("— 表示未确认的计数。按字节排序时，未知值排在末尾。");
            }
            Guid? SelectedId() => list.SelectedItem is ListViewItem { Tag: Guid id } selected && list.Items.Contains(selected) ? id : null;
            void RestoreVisibleSelection(Guid? selected)
            {
                if (selected is not Guid id) return;
                foreach (var view in list.Items.OfType<ListViewItem>())
                    if (view.Tag is Guid visibleId && visibleId == id) { list.SelectedItem = view; return; }
            }
            bool CanCloseSelection() => !busy && !showApps && current is not null && !token.IsCancellationRequested &&
                ReferenceEquals(_model.ActiveConnection, session) && _model.IsConnected && SelectedId().HasValue;
            void UpdateCloseAction() => closeOne.IsEnabled = CanCloseSelection();
            void SortRows()
            {
                if (sort.SelectedIndex < 0 || sort.SelectedIndex > 3) return;
                order = (LiveConnectionOrder)sort.SelectedIndex;
                if (current is null || showApps || token.IsCancellationRequested) return;
                var next = LiveConnectionOrdering.Order(cached, order);
                if (ordered.SequenceEqual(next)) return;
                var selected = SelectedId();
                list.SelectedItem = null;
                foreach (var (_, view) in ordered)
                    if (view.IsValueCreated && view.Value.IsSelected) view.Value.IsSelected = false;
                list.Items.Clear(); // explicit user reorder; incremental filtering still retains existing rows
                ordered = next;
                lastTerm = null;
                FilterRows();
                RestoreVisibleSelection(selected);
                UpdateCloseAction();
            }
            sort.SelectionChanged += (_, _) => SortRows();
            filter.TextChanged += (_, _) => { selectionEpoch.Invalidate(); FilterRows(); };
            protocolSelector.SelectionChanged += (_, _) =>
            {
                if (protocolSelector.SelectedItem is not SelectorBarItem selected) return;
                var index = protocolSelector.Items.IndexOf(selected);
                if (index < 0 || index > 3 || protocol == (LiveConnectionProtocol)index) return;
                protocol = (LiveConnectionProtocol)index;
                selectionEpoch.Invalidate();
                FilterRows();
            };
            var find = new Microsoft.UI.Xaml.Input.KeyboardAccelerator
            {
                Key = global::Windows.System.VirtualKey.F, Modifiers = global::Windows.System.VirtualKeyModifiers.Control,
            };
            find.Invoked += (_, args) =>
            {
                var target = showApps ? appFilter : filter;
                target.Focus(FocusState.Keyboard); target.SelectAll(); args.Handled = true;
            };
            body.KeyboardAccelerators.Add(find);
            void FilterKeyDown(object sender, Microsoft.UI.Xaml.Input.KeyRoutedEventArgs args)
            {
                var target = (TextBox)sender;
                if (args.Key == global::Windows.System.VirtualKey.Escape && target.Text.Length > 0)
                { target.Text = ""; args.Handled = true; }
                else if (args.Key == global::Windows.System.VirtualKey.Enter) args.Handled = true;
            }
            filter.KeyDown += FilterKeyDown; appFilter.KeyDown += FilterKeyDown;

            async Task ReadPageAsync(bool requestedApps, Guid? endId, ConnectionSelectionEpoch.Bookmark? keepSelection)
            {
                current = null; lastTerm = lastAppTerm = null; cached.Clear(); ordered = []; hasUnknownCounters = false; appRows.Clear();
                appList.Items.Clear(); list.SelectedItem = null; list.Items.Clear(); ResetDraftAction(); status.Text = L.T("正在读取连接…");
                try
                {
                    if (endId.HasValue) await _model.CloseConnectionAsync(session, endId.Value, token);
                    var snapshot = await _model.ListConnectionsAsync(session, token, requestedApps);
                    if (token.IsCancellationRequested || requestedApps != showApps) return;
                    if (requestedApps)
                    {
                        var (down, up) = snapshot.Apps?.ObservedBytes() ?? (0m, 0m);
                        sampleVolume = snapshot.Apps is null ? "" : L.F($"可见代理流量：下载 {FormatObservedCounter(down)}，上传 {FormatObservedCounter(up)}。");
                        appRows.AddRange(BuildObservedAppRows(snapshot, down + up)); current = snapshot; FilterApps(); return;
                    }
                    foreach (var row in snapshot.Rows)
                    {
                        // Freeze the same display strings at read time. Only the native
                        // elements are deferred until the current snapshot's filter needs them.
                        var hostText = string.IsNullOrEmpty(row.Host) ? L.T("未知目标") : row.Host;
                        var counterText = $"{(row.Network.Length == 0 ? L.T("未知协议") : row.Network)}  {row.Rule}     ↓ {FormatRowCounter(row.MeasuredDownload)}   ↑ {FormatRowCounter(row.MeasuredUpload)}";
                        cached.Add((row, new Lazy<ListViewItem>(() =>
                        {
                            var details = new StackPanel { Spacing = 2 };
                            details.Children.Add(new TextBlock { Text = hostText, TextTrimming = TextTrimming.CharacterEllipsis });
                            details.Children.Add(new TextBlock { Text = counterText, FontSize = 12, Opacity = 0.8,
                                TextTrimming = TextTrimming.CharacterEllipsis });
                            return new ListViewItem { Content = details, Tag = row.Id, HorizontalContentAlignment = HorizontalAlignment.Stretch };
                        }, isThreadSafe: false)));
                    }
                    ordered = LiveConnectionOrdering.Order(cached, order);
                    hasUnknownCounters = snapshot.Rows.Any(row => row.MeasuredDownload is null || row.MeasuredUpload is null);
                    current = snapshot;
                    FilterRows();
                    if (ReferenceEquals(_model.ActiveConnection, session) && _model.IsConnected)
                        RestoreVisibleSelection(selectionEpoch.Resolve(keepSelection));
                }
                catch (OperationCanceledException) when (token.IsCancellationRequested) { }
                catch (Exception error) when (error is IOException or InvalidDataException or InvalidOperationException or HttpRequestException or
                    OperationCanceledException or System.Text.Json.JsonException)
                { if (!token.IsCancellationRequested && requestedApps == showApps) status.Text = L.T("无法读取连接。请确认仍已连接，并使用与客户端配套的服务。"); }
            }
            async Task ReloadAsync(Guid? endId = null)
            {
                if (busy || token.IsCancellationRequested) return;
                ConnectionSelectionEpoch.Bookmark? keepSelection = !showApps && current is not null && !endId.HasValue
                    ? selectionEpoch.Capture(SelectedId()) : null;
                busy = true;
                closeOne.IsEnabled = refresh.IsEnabled = false;
                try
                {
                    // Leave native navigation focusable. Only one read runs at once;
                    // if the view changed meanwhile, fetch only the final selection.
                    bool requestedApps;
                    do
                    {
                        requestedApps = showApps;
                        await ReadPageAsync(requestedApps, endId, keepSelection);
                        endId = null; keepSelection = null; // never replay an action or old selection for another view
                    } while (!token.IsCancellationRequested && requestedApps != showApps);
                }
                finally { busy = false; if (!token.IsCancellationRequested) { refresh.IsEnabled = true; UpdateCloseAction(); ResetDraftAction(); } }
            }
            async Task SwitchAsync(bool toApps)
            {
                if (toApps == showApps || token.IsCancellationRequested) return;
                selectionEpoch.Invalidate();
                showApps = toApps;
                connectionFilters.Visibility = protocolPanel.Visibility = list.Visibility = closeOne.Visibility = showApps ? Visibility.Collapsed : Visibility.Visible;
                UpdateCloseAction();
                appFilter.Visibility = appList.Visibility = draftRule.Visibility = showApps ? Visibility.Visible : Visibility.Collapsed;
                ResetDraftAction();
                await ReloadAsync();
            }
            tabs.SelectionChanged += async (_, _) =>
            {
                if (tabs.SelectedItem is { } selected) await SwitchAsync(ReferenceEquals(selected, appsTab));
            };
            list.SelectionChanged += (_, _) => UpdateCloseAction();
            refresh.Click += async (_, _) => await ReloadAsync();
            closeOne.Click += async (_, _) => { if (CanCloseSelection() && SelectedId() is Guid id) await ReloadAsync(id); };
            draftRule.Click += (_, _) =>
            {
                if (busy || !showApps || current is null || token.IsCancellationRequested || !_dataLoaded || !_model.LibraryViewUsable ||
                    !ReferenceEquals(_model.ActiveConnection, session) || appList.SelectedItem is not ListViewItem { Tag: string name })
                { ResetDraftAction(); return; }
                var state = ObservedRouteDraft.Assess(name, ProcessNameBox.Text, _model.AppRoutes);
                if (state is ObservedRouteDraftState.Unavailable or ObservedRouteDraftState.AlreadySaved) { ResetDraftAction(); return; }
                if (state == ObservedRouteDraftState.ConfirmReplacement && (pendingApp != name || confirmedDraft != ProcessNameBox.Text))
                {
                    pendingApp = name; confirmedDraft = ProcessNameBox.Text;
                    draftRule.Content = L.T("替换草稿进程名");
                    draftWarning.Text = L.T("已有未保存的进程名。再次点击只替换进程名，其他设置不变。");
                    draftWarning.Visibility = Visibility.Visible;
                    return;
                }
                selectedForRoute = name; replacedDraft = state == ObservedRouteDraftState.ConfirmReplacement ? confirmedDraft : null;
                dialog.Hide();
            };
            dialog.Opened += async (_, _) => await ReloadAsync();
            dialog.Closing += (_, _) => life.Cancel();
            await dialog.ShowAsync();
            if (selectedForRoute is not { } appName || _closed || _lifetime.IsCancellationRequested || !_dataLoaded || !_model.LibraryViewUsable || !ReferenceEquals(_model.ActiveConnection, session)) return;
            var latest = ObservedRouteDraft.Assess(appName, ProcessNameBox.Text, _model.AppRoutes);
            if (latest != ObservedRouteDraftState.Ready && !(latest == ObservedRouteDraftState.ConfirmReplacement && replacedDraft == ProcessNameBox.Text)) return;
            NavigateTo("2");
            ProcessNameBox.Text = appName;
            // The closing dialog restores its own focus. Wait for the newly shown
            // routing page's layout, without stealing focus after a later navigation.
            DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
            {
                if (_closed || _page != "2" || !_dataLoaded || !_model.LibraryViewUsable || ProcessNameBox.Text != appName) return;
                RoutesPanel.UpdateLayout();
                ProcessNameBox.Focus(FocusState.Keyboard);
            });
            MessageText.Text = L.T("已填入进程名。选择出口后保存规则；现在尚未更改分流。");
        }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
        { if (!_closed) MessageText.Text = L.T("请先关闭当前面板，再查看连接"); }
        finally { life.Cancel(); _connectionsOpen = false; }

    }

    private static IEnumerable<(ActiveAppBytes, ListViewItem)> BuildObservedAppRows(ConnectionSnapshot snapshot, decimal total)
    {
        if (snapshot.Apps is not { } sample) yield break;
        foreach (var app in sample.ProxyApps)
        {
            var name = app.Name ?? L.T("未识别应用");
            var part = app.ObservedSharePercent(total);
            var tile = new StackPanel { Spacing = 3 };
            tile.Children.Add(new TextBlock { Text = name, TextTrimming = TextTrimming.CharacterEllipsis });
            tile.Children.Add(new TextBlock { Text = L.F($"下载 {FormatCounter(app.Download)}，上传 {FormatCounter(app.Upload)}，{app.Connections} 个连接"),
                TextWrapping = TextWrapping.Wrap, Opacity = 0.82 });
            if (part is double percent)
            {
                var bar = new ProgressBar { Minimum = 0, Maximum = 100, Value = percent, Height = 3, Margin = new Thickness(0, 2, 0, 4) };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(bar, L.F($"占本次可见代理流量 {Math.Round(percent)}%"));
                tile.Children.Add(bar);
            }
            yield return (app, new ListViewItem { Content = tile, Tag = app.Name, HorizontalContentAlignment = HorizontalAlignment.Stretch });
        }
    }

    private static string FormatObservedAppSummary(ConnectionSnapshot snapshot, string sampleVolume, int? matches)
    {
        if (snapshot.Apps is not { } sample) return L.T("此快照没有应用统计；旧版服务不支持此功能。");
        var filtered = matches is int n && sample.ProxyApps.Length > 0
            ? L.F($"匹配的应用分组：{n}/{sample.ProxyApps.Length}。") + "\n" : "";
        return filtered + sampleVolume + "\n" + L.T("只统计刷新时仍打开的代理连接，按已传字节排序；不是历史用量。") + "\n" +
            L.F($"本次观察 {snapshot.Rows.Length}/{snapshot.Total} 个连接；排除直连 {sample.Direct} 个、未分类 {sample.Unclassified} 个。") +
            (sample.ProxyApps.Length == 0 ? "\n" + L.T("当前没有观察到可计量的代理连接。") : "");
    }

    private static string FormatInspectorSummary(ConnectionSnapshot snapshot, int? matches = null)
    {
        var rows = snapshot.Total == 0 ? L.T("暂无活动连接") : L.F($"已显示 {snapshot.Rows.Length} / {snapshot.Total} 个连接");
        if (matches is int count)
            rows = L.F($"本次快照：匹配 {count} 个；已检查 {snapshot.Rows.Length} 个，共 {snapshot.Total} 个连接。");
        return snapshot.Totals is not { } totals ? rows : rows + "\n" +
            L.F($"内核累计（含直连）：下载 {FormatCounter(totals.Download)}，上传 {FormatCounter(totals.Upload)}");
    }

    private static string FormatObservedCounter(decimal bytes) => bytes <= long.MaxValue
        ? FormatCounter((long)bytes)
        : (bytes / 1152921504606846976m).ToString("0.##", System.Globalization.CultureInfo.InvariantCulture) + " EiB";

    private static string FormatRowCounter(long? bytes) => bytes is long count ? FormatCounter(count) : "—";
    private static string FormatCounter(long bytes) => bytes < 1024 ? $"{bytes} B" : Volume(bytes);
    private static string Volume(long value) { var (amount, unit) = RateFormat.Total(value); return $"{amount} {unit}"; }
}
