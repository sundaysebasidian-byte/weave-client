using Microsoft.UI.Dispatching;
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
        if (_closed || _shuttingDown || _eventsOpen || _connectionsOpen) return;
        _eventsOpen = true;
        Action? retire = null;
        CancellationTokenRegistration lifetime = default;
        try
        {
            var status = new TextBlock { TextWrapping = TextWrapping.Wrap };
            var lastAttempt = new TextBlock { TextWrapping = TextWrapping.Wrap, IsTextSelectionEnabled = true };
            var list = new ListView { SelectionMode = ListViewSelectionMode.None, MinWidth = 265, MaxHeight = 210 };
            var refresh = new Button { Content = L.T("刷新") };
            var clear = new Button { Content = L.T("清除记录") };
            var copy = new Button { Content = L.T("复制最近诊断") };
            var controls = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            controls.Children.Add(refresh); controls.Children.Add(clear);
            var body = new StackPanel { Spacing = 10 };
            copy.HorizontalAlignment = HorizontalAlignment.Left;
            body.Children.Add(controls); body.Children.Add(lastAttempt); body.Children.Add(copy); body.Children.Add(status); body.Children.Add(list);

            var journal = _model.SessionEvents;
            var attempts = _model.ConnectionAttempts;
            int live = 1, renderQueued = 0;
            bool IsLive() => Volatile.Read(ref live) != 0 && _eventsOpen && !_closed && !_shuttingDown;
            void Render()
            {
                if (!IsLive()) return;
                try
                {
                    var rows = journal.Latest();
                    if (!IsLive()) return;
                    list.Items.Clear();
                    foreach (var row in rows)
                    {
                        if (!IsLive()) return;
                        list.Items.Add($"{row.At.ToLocalTime():HH:mm:ss}    {L.T(row.MessageKey)}");
                    }
                    if (!IsLive()) return;
                    status.Text = list.Items.Count == 0 ? L.T("暂无会话事件") : L.T("仅保留本次运行的连接状态，不记录访问目标。");
                    var recent = attempts.Latest();
                    lastAttempt.Text = recent is null ? L.T("暂无最近连接诊断") : ConnectionAttemptText.Format(recent);
                    copy.IsEnabled = recent is not null;
                    clear.IsEnabled = list.Items.Count != 0 || recent is not null;
                }
                catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
                { System.Diagnostics.Debug.WriteLine("Session event view unavailable: " + error.GetType().Name); }
            }
            // A journal transition may arrive under a model lock or on a worker.
            // Queue only one UI refresh; clear the flag before reading the latest
            // snapshot so a concurrent transition cannot be missed.
            void QueueRender()
            {
                if (Volatile.Read(ref live) == 0 || Interlocked.Exchange(ref renderQueued, 1) != 0) return;
                bool queued = false;
                try
                {
                    queued = DispatcherQueue.TryEnqueue(() =>
                    {
                        Interlocked.Exchange(ref renderQueued, 0);
                        Render();
                    });
                }
                catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
                { System.Diagnostics.Debug.WriteLine("Session event dispatch unavailable: " + error.GetType().Name); }
                if (!queued) Interlocked.Exchange(ref renderQueued, 0);
            }
            EventHandler changed = (_, _) => QueueRender();
            void Retire()
            {
                if (Interlocked.Exchange(ref live, 0) == 0) return;
                journal.Changed -= changed;
                attempts.Changed -= changed;
            }
            retire = Retire;
            refresh.Click += (_, _) => Render();
            clear.Click += (_, _) =>
            {
                if (!IsLive()) return;
                journal.Clear();
                if (!attempts.Clear()) Toast(L.T("最近诊断未能清除，请重试"), MessageKind.Warning);
                Render();
            };
            copy.Click += (_, _) =>
            {
                if (IsLive() && attempts.Latest() is { } recent)
                    CopyText(ConnectionAttemptText.Format(recent), L.T("已复制脱敏连接诊断"));
            };

            var dialog = new ContentDialog { Title = L.T("连接事件"), XamlRoot = RootGrid.XamlRoot,
                RequestedTheme = RootGrid.ActualTheme, Content = body, CloseButtonText = L.T("关闭连接事件") };
            dialog.Closing += (_, _) => Retire();
            journal.Changed += changed;
            attempts.Changed += changed;
            lifetime = _lifetime.Token.Register(Retire);
            if (!IsLive()) return;
            Render();
            await dialog.ShowAsync();
        }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
        { if (!_closed) MessageText.Text = L.T("请先关闭当前面板，再查看连接"); }
        finally
        {
            retire?.Invoke();
            lifetime.Dispose();
            _eventsOpen = false;
        }
    }

    // Manual snapshots by default. Live refresh is explicit per modal and only
    // while the current owned inspector is foreground, never for an inactive app.
    private async void OpenConnections_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _connectionsOpen || _eventsOpen) return;
        if (_model.ActiveConnection is not { } session || !_model.IsConnected || _model.IsPreviewSession)
        { MessageText.Text = L.T("请先连接，再查看活动连接"); return; }
        _connectionsOpen = true;
        var revision = _model.NetworkRevision;
        using var lease = new ConnectionInspectorLease(session, revision, _lifetime.Token);
        var token = lease.Token;
        EventHandler? statusHandler = null;
        Task? pendingRead = null;
        Action? retireAutoRefresh = null;
        try
        {
            var status = new TextBlock { TextWrapping = TextWrapping.Wrap };
            var list = new ListView { SelectionMode = ListViewSelectionMode.Single, MaxHeight = 370, MinWidth = 280,
                HorizontalContentAlignment = HorizontalAlignment.Stretch };
            var refresh = new Button { Content = L.T("刷新") };
            var autoRefresh = new CheckBox { Content = L.T("自动刷新（5 秒）"), IsChecked = false };
            const string autoRefreshHelpKey = "仅在此前台面板自动刷新；编辑筛选、选中条目或确认操作时暂停。";
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(autoRefresh, "ConnectionInspectorAutoRefresh");
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetHelpText(autoRefresh, L.T(autoRefreshHelpKey));
            // This help is visible without a focus-triggered popup obscuring other modal actions.
            var autoRefreshSection = new StackPanel { Spacing = 2 };
            autoRefreshSection.Children.Add(autoRefresh);
            autoRefreshSection.Children.Add(new TextBlock {
                Text = L.T(autoRefreshHelpKey), TextWrapping = TextWrapping.Wrap, FontSize = 12, Opacity = 0.72
            });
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
            var filterHelp = L.T("按 Ctrl+F 聚焦筛选框；可按目标、协议或规则筛选。");
            ToolTipService.SetToolTip(filter, filterHelp);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetHelpText(filter, filterHelp);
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
            var appFilterHelp = L.T("按 Ctrl+F 聚焦筛选框；可按应用名称筛选。");
            ToolTipService.SetToolTip(appFilter, appFilterHelp);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetHelpText(appFilter, appFilterHelp);
            var showApps = false;
            var closeOne = new Button { Content = L.T("结束选中连接"), IsEnabled = false };
            var closeFiltered = new Button { Content = L.T("结束筛选结果"), IsEnabled = false, Visibility = Visibility.Collapsed };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(closeFiltered, "CloseFilteredConnections");
            var batchNotice = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(batchNotice, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
            var batchControls = new StackPanel { Spacing = 6, Visibility = Visibility.Collapsed };
            batchControls.Children.Add(closeFiltered); batchControls.Children.Add(batchNotice);
            var controls = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            var draftWarning = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(draftWarning, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
            var draftRule = new Button { Content = L.T("起草分流规则"), IsEnabled = false, Visibility = Visibility.Collapsed };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(draftRule, "DraftObservedAppRoute");
            controls.Children.Add(refresh); controls.Children.Add(closeOne); controls.Children.Add(draftRule);
            var body = new StackPanel { Spacing = 12 };
            body.Children.Add(tabs); body.Children.Add(connectionFilters); body.Children.Add(protocolPanel); body.Children.Add(appFilter); body.Children.Add(controls); body.Children.Add(batchControls); body.Children.Add(draftWarning); body.Children.Add(autoRefreshSection); body.Children.Add(status); body.Children.Add(list); body.Children.Add(appList);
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
            FilteredConnectionClose? batchIntent = null;
            CancellationTokenSource? batchCancel = null;
            ulong batchVersion = 0;
            var appRows = new List<(ActiveAppBytes Model, Lazy<ListViewItem> View)>();
            string? lastTerm = null, lastAppTerm = null;
            string sampleVolume = "";
            string? pendingApp = null, confirmedDraft = null, selectedForRoute = null, replacedDraft = null;
            var rowFence = new InspectorRowMutationFence(ClearRetiredSnapshot);
            void MutateRows(Action mutation) => rowFence.Mutate(mutation);
            void ClearRetiredSnapshot()
            {
                // This modal belongs to a retired endpoint/revision. Never
                // show its observed bytes or actionable rows as current.
                retireAutoRefresh?.Invoke();
                current = null;
                lastTerm = lastAppTerm = null;
                lastProtocol = null;
                sampleVolume = "";
                hasUnknownCounters = false;
                pendingApp = confirmedDraft = selectedForRoute = replacedDraft = null;
                selectionEpoch.Invalidate();
                InvalidateBatchState();
                cached.Clear(); ordered = []; appRows.Clear();
                var retiredMessage = L.T("活动连接所属的会话或网络已变化。旧快照已清除；关闭并重新打开查看当前连接。");
                try
                {
                    closeOne.IsEnabled = refresh.IsEnabled = draftRule.IsEnabled = closeFiltered.IsEnabled = autoRefresh.IsEnabled = false;
                    closeFiltered.Visibility = batchNotice.Visibility = batchControls.Visibility = Visibility.Collapsed;
                    closeFiltered.Content = L.T("结束筛选结果");
                    batchNotice.Text = "";
                    tabs.IsEnabled = filter.IsEnabled = sort.IsEnabled = protocolSelector.IsEnabled = appFilter.IsEnabled = false;
                    status.Text = retiredMessage;
                    draftWarning.Visibility = Visibility.Collapsed;
                    draftWarning.Text = "";
                    list.SelectedItem = null; appList.SelectedItem = null;
                    list.Items.Clear(); appList.Items.Clear();
                }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                {
                    // A failing retired UI must not become an actionable
                    // historical surface. The logical lease is already
                    // canceled; close the unusable dialog if still possible.
                    System.Diagnostics.Debug.WriteLine("Inspector retirement view unavailable: " + error.GetType().Name);
                    try { dialog.Hide(); }
                    catch (Exception hideError) when (hideError is InvalidOperationException or System.Runtime.InteropServices.COMException)
                    { System.Diagnostics.Debug.WriteLine("Inspector retirement close unavailable: " + hideError.GetType().Name); }
                    try { if (!_closed) MessageText.Text = L.T("请先关闭当前面板，再查看连接"); }
                    catch (Exception messageError) when (messageError is InvalidOperationException or System.Runtime.InteropServices.COMException)
                    { System.Diagnostics.Debug.WriteLine("Inspector retirement message unavailable: " + messageError.GetType().Name); }
                }
            }
            bool RequireLiveOwner(bool? requestedApps = null)
            {
                if (_closed || lease.IsClosed || lease.IsRetired || token.IsCancellationRequested) return false;
                var active = _model.ActiveConnection;
                var observedRevision = _model.NetworkRevision;
                var connected = _model.IsConnected;
                if (lease.TryRetireIfChanged(active, observedRevision, connected))
                {
                    rowFence.RequestClear();
                    return false;
                }
                return requestedApps is bool view
                    ? lease.CanPublish(active, observedRevision, connected, view, showApps)
                    : lease.CanUse(active, observedRevision, connected);
            }
            void ResetDraftAction()
            {
                if (rowFence.IsMutating || _closed || lease.IsClosed || token.IsCancellationRequested) return;
                pendingApp = confirmedDraft = null;
                draftWarning.Visibility = Visibility.Collapsed;
                if (!RequireLiveOwner()) return;
                if (!_dataLoaded || !_model.LibraryViewUsable)
                {
                    draftRule.Content = L.T("起草分流规则");
                    draftRule.IsEnabled = false;
                    return;
                }
                var name = (appList.SelectedItem as ListViewItem)?.Tag as string;
                var state = ObservedRouteDraft.Assess(name, ProcessNameBox.Text, _model.AppRoutes);
                if (!RequireLiveOwner()) return;
                draftRule.Content = L.T(state == ObservedRouteDraftState.AlreadySaved ? "已有分流规则" : "起草分流规则");
                draftRule.IsEnabled = !busy && current is not null && showApps
                    && state is ObservedRouteDraftState.Ready or ObservedRouteDraftState.ConfirmReplacement;
            }
            appList.SelectionChanged += (_, _) => ResetDraftAction();
            void FilterApps()
            {
                if (!RequireLiveOwner() || current is null || !showApps) return;
                string term = appFilter.Text.Trim();
                if (string.Equals(term, lastAppTerm, StringComparison.OrdinalIgnoreCase)) return;
                lastAppTerm = term;
                string unknown = L.T("未识别应用");
                try
                {
                    MutateRows(() => OrderedFilter.ApplyLazy(appRows, appList.Items, model => model.MatchesInspectorFilter(term, unknown),
                        view => { if (view.IsSelected) view.IsSelected = false; }));
                }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                {
                    if (!RequireLiveOwner()) return;
                    current = null; lastAppTerm = null; appRows.Clear();
                    draftRule.IsEnabled = false;
                    MutateRows(() => { appList.SelectedItem = null; appList.Items.Clear(); });
                    if (RequireLiveOwner()) status.Text = L.T("无法读取连接。请确认仍已连接，并使用与客户端配套的服务。");
                    return;
                }
                // SelectionChanged can synchronously retire an owner while
                // the incremental filter is mutating the native Items list.
                if (!RequireLiveOwner() || current is null) return;
                ResetDraftAction();
                if (!RequireLiveOwner() || current is null) return;
                status.Text = FormatObservedAppSummary(current, sampleVolume, term.Length == 0 ? null : appList.Items.Count);
            }
            appFilter.TextChanged += (_, _) => FilterApps();
            void FilterRows()
            {
                if (!RequireLiveOwner() || current is null || showApps) return;
                string term = filter.Text.Trim();
                if (string.Equals(term, lastTerm, StringComparison.OrdinalIgnoreCase) && lastProtocol == protocol) return;
                lastTerm = term;
                lastProtocol = protocol;
                try
                {
                    MutateRows(() => OrderedFilter.ApplyLazy(ordered, list.Items, model => model.MatchesInspectorFilter(term) && model.MatchesInspectorProtocol(protocol), view =>
                    {
                        // A detached ListViewItem can retain IsSelected and reselect itself when it returns.
                        if (view.IsSelected) view.IsSelected = false;
                    }));
                }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                {
                    // A deferred view can fail during a filter event, outside the read's
                    // error handler. No partial snapshot may leave an actionable old row.
                    if (!RequireLiveOwner()) return;
                    current = null; lastTerm = null; lastProtocol = null; hasUnknownCounters = false;
                    InvalidateBatch();
                    closeOne.IsEnabled = closeFiltered.IsEnabled = false; cached.Clear(); ordered = [];
                    if (!token.IsCancellationRequested)
                    {
                        MutateRows(() => { list.SelectedItem = null; list.Items.Clear(); });
                        if (RequireLiveOwner()) status.Text = L.T("无法读取连接。请确认仍已连接，并使用与客户端配套的服务。");
                    }
                    return;
                }
                if (!RequireLiveOwner() || current is null) return;
                if (list.SelectedItem is ListViewItem selected && !list.Items.Contains(selected))
                    MutateRows(() => list.SelectedItem = null);
                UpdateCloseAction();
                if (!RequireLiveOwner() || current is null) return;
                status.Text = FormatInspectorSummary(current, term.Length == 0 && protocol == LiveConnectionProtocol.All ? null : list.Items.Count);
                if (hasUnknownCounters)
                    status.Text += "\n" + L.T("— 表示未确认的计数。按字节排序时，未知值排在末尾。");
            }
            Guid? SelectedId() => list.SelectedItem is ListViewItem { Tag: Guid id } selected && list.Items.Contains(selected) ? id : null;
            void RestoreVisibleSelection(Guid? selected)
            {
                if (selected is not Guid id) return;
                foreach (var view in list.Items.OfType<ListViewItem>())
                    if (view.Tag is Guid visibleId && visibleId == id) { MutateRows(() => list.SelectedItem = view); return; }
            }
            bool CanCloseSelection() => RequireLiveOwner() && !busy && !showApps && current is not null && SelectedId().HasValue;
            Guid[] VisibleIds() => list.Items.Select(item =>
                item is ListViewItem { Tag: Guid id } ? id : Guid.Empty).ToArray();
            void SetBatchNotice(string value)
            {
                batchNotice.Text = value;
                batchNotice.Visibility = value.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
                batchControls.Visibility = !showApps && (closeFiltered.Visibility == Visibility.Visible || value.Length != 0)
                    ? Visibility.Visible : Visibility.Collapsed;
            }
            void InvalidateBatchState()
            {
                batchVersion = unchecked(batchVersion + 1);
                batchIntent = null;
                batchCancel?.Cancel();
            }
            void InvalidateBatch()
            {
                InvalidateBatchState();
                closeFiltered.Content = L.T("结束筛选结果");
                SetBatchNotice("");
            }
            void UpdateFilteredCloseAction()
            {
                var active = !showApps && current is not null &&
                    FilteredConnectionClose.HasFilter(filter.Text, protocol);
                closeFiltered.Visibility = active ? Visibility.Visible : Visibility.Collapsed;
                batchControls.Visibility = !showApps && (active || batchNotice.Visibility == Visibility.Visible)
                    ? Visibility.Visible : Visibility.Collapsed;
                closeFiltered.IsEnabled = active && !busy && RequireLiveOwner() && current is { } snapshot &&
                    FilteredConnectionClose.TryCreate(snapshot, filter.Text, protocol, VisibleIds()) is not null;
                if (!busy && active && list.Items.Count > FilteredConnectionClose.Limit)
                    SetBatchNotice(L.F($"请缩小筛选范围，每次最多结束 {FilteredConnectionClose.Limit} 个显示的连接。"));
            }
            void UpdateCloseAction()
            {
                if (rowFence.IsMutating || _closed || lease.IsClosed || token.IsCancellationRequested) return;
                var enabled = CanCloseSelection();
                if (_closed || lease.IsClosed || token.IsCancellationRequested) return;
                closeOne.IsEnabled = enabled;
                UpdateFilteredCloseAction();
            }
            void SortRows()
            {
                if (!RequireLiveOwner() || sort.SelectedIndex < 0 || sort.SelectedIndex > 3) return;
                order = (LiveConnectionOrder)sort.SelectedIndex;
                if (!RequireLiveOwner() || current is null || showApps) return;
                var next = LiveConnectionOrdering.Order(cached, order);
                if (ordered.SequenceEqual(next)) return;
                var selected = SelectedId();
                MutateRows(() =>
                {
                    list.SelectedItem = null;
                    foreach (var (_, view) in ordered)
                        if (view.IsValueCreated && view.Value.IsSelected) view.Value.IsSelected = false;
                    list.Items.Clear(); // explicit user reorder; incremental filtering still retains existing rows
                });
                if (!RequireLiveOwner()) return;
                ordered = next;
                lastTerm = null;
                FilterRows();
                if (!RequireLiveOwner()) return;
                RestoreVisibleSelection(selected);
                UpdateCloseAction();
            }
            sort.SelectionChanged += (_, _) => { InvalidateBatch(); SortRows(); UpdateCloseAction(); };
            filter.TextChanged += (_, _) => { InvalidateBatch(); selectionEpoch.Invalidate(); FilterRows(); UpdateCloseAction(); };
            protocolSelector.SelectionChanged += (_, _) =>
            {
                if (!RequireLiveOwner() || protocolSelector.SelectedItem is not SelectorBarItem selected) return;
                var index = protocolSelector.Items.IndexOf(selected);
                if (index < 0 || index > 3 || protocol == (LiveConnectionProtocol)index) return;
                InvalidateBatch();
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
                if (!RequireLiveOwner()) return;
                var target = showApps ? appFilter : filter;
                target.Focus(FocusState.Keyboard); target.SelectAll(); args.Handled = true;
            };
            // Keep Ctrl+F dialog-wide, but associate the help with its actual
            // filter fields rather than a tooltip floating over unrelated content.
            body.KeyboardAcceleratorPlacementMode = Microsoft.UI.Xaml.Input.KeyboardAcceleratorPlacementMode.Hidden;
            body.KeyboardAccelerators.Add(find);
            void FilterKeyDown(object sender, Microsoft.UI.Xaml.Input.KeyRoutedEventArgs args)
            {
                if (!RequireLiveOwner()) return;
                var target = (TextBox)sender;
                if (args.Key == global::Windows.System.VirtualKey.Escape && target.Text.Length > 0)
                { target.Text = ""; args.Handled = true; }
                else if (args.Key == global::Windows.System.VirtualKey.Enter) args.Handled = true;
            }
            filter.KeyDown += FilterKeyDown; appFilter.KeyDown += FilterKeyDown;

            async Task ReadPageAsync(bool requestedApps, Guid? endId, ConnectionSelectionEpoch.Bookmark? keepSelection)
            {
                if (!RequireLiveOwner(requestedApps)) return;
                current = null; lastTerm = lastAppTerm = null; cached.Clear(); ordered = []; hasUnknownCounters = false; appRows.Clear();
                MutateRows(() => { appList.Items.Clear(); list.SelectedItem = null; list.Items.Clear(); });
                if (!RequireLiveOwner(requestedApps)) return;
                ResetDraftAction();
                if (!RequireLiveOwner(requestedApps)) return;
                status.Text = L.T("正在读取连接…");
                try
                {
                    if (endId.HasValue)
                    {
                        await _model.CloseConnectionAsync(session, revision, endId.Value, token);
                        if (!RequireLiveOwner(requestedApps)) return;
                    }
                    var snapshot = await _model.ListConnectionsAsync(session, token, requestedApps);
                    // The caller's session/revision and current tab can change
                    // during the native controller or broker await.
                    if (!RequireLiveOwner(requestedApps)) return;
                    if (requestedApps)
                    {
                        var (down, up) = snapshot.Apps?.ObservedBytes() ?? (0m, 0m);
                        sampleVolume = snapshot.Apps is null ? "" : L.F($"可见代理流量：下载 {FormatObservedCounter(down)}，上传 {FormatObservedCounter(up)}。");
                        appRows.AddRange(BuildObservedAppRows(snapshot, down + up));
                        if (!RequireLiveOwner(requestedApps)) return;
                        current = snapshot; FilterApps(); return;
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
                    if (!RequireLiveOwner(requestedApps)) return;
                    current = snapshot;
                    FilterRows();
                    if (RequireLiveOwner(requestedApps))
                    {
                        RestoreVisibleSelection(selectionEpoch.Resolve(keepSelection));
                        UpdateCloseAction();
                    }
                }
                catch (OperationCanceledException) when (token.IsCancellationRequested) { }
                catch (Exception error) when (error is IOException or InvalidDataException or InvalidOperationException or HttpRequestException or
                    OperationCanceledException or System.Text.Json.JsonException or System.Runtime.InteropServices.COMException)
                { if (RequireLiveOwner(requestedApps)) status.Text = L.T("无法读取连接。请确认仍已连接，并使用与客户端配套的服务。"); }
            }
            Task ReloadAsync(Guid? endId = null)
            {
                if (busy || !RequireLiveOwner()) return Task.CompletedTask;
                InvalidateBatch();
                return pendingRead = ReloadCoreAsync(endId);
            }
            async Task ReloadCoreAsync(Guid? endId)
            {
                ConnectionSelectionEpoch.Bookmark? keepSelection = !showApps && current is not null && !endId.HasValue
                    ? selectionEpoch.Capture(SelectedId()) : null;
                busy = true;
                closeOne.IsEnabled = refresh.IsEnabled = closeFiltered.IsEnabled = false;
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
                    } while (RequireLiveOwner() && requestedApps != showApps);
                }
                finally { busy = false; if (RequireLiveOwner()) { refresh.IsEnabled = true; UpdateCloseAction(); ResetDraftAction(); } }
            }
            async Task SwitchAsync(bool toApps)
            {
                if (!RequireLiveOwner() || toApps == showApps) return;
                selectionEpoch.Invalidate();
                InvalidateBatch();
                showApps = toApps;
                connectionFilters.Visibility = protocolPanel.Visibility = list.Visibility = closeOne.Visibility = showApps ? Visibility.Collapsed : Visibility.Visible;
                UpdateCloseAction();
                if (!RequireLiveOwner()) return;
                appFilter.Visibility = appList.Visibility = draftRule.Visibility = showApps ? Visibility.Visible : Visibility.Collapsed;
                ResetDraftAction();
                await ReloadAsync();
            }
            tabs.SelectionChanged += async (_, _) =>
            {
                if (RequireLiveOwner() && tabs.SelectedItem is { } selected) await SwitchAsync(ReferenceEquals(selected, appsTab));
            };
            list.SelectionChanged += (_, _) => UpdateCloseAction();
            refresh.Click += async (_, _) => await ReloadAsync();
            closeOne.Click += async (_, _) => { if (CanCloseSelection() && SelectedId() is Guid id) await ReloadAsync(id); };
            async Task RunConfirmedBatchAsync(FilteredConnectionClose intent, ulong confirmedVersion)
            {
                using var action = CancellationTokenSource.CreateLinkedTokenSource(token);
                batchCancel = action;
                batchIntent = null;
                busy = true;
                closeFiltered.Content = L.T("结束筛选结果");
                closeFiltered.IsEnabled = closeOne.IsEnabled = refresh.IsEnabled = false;
                tabs.IsEnabled = filter.IsEnabled = sort.IsEnabled = protocolSelector.IsEnabled = false;
                SetBatchNotice(L.T("正在结束已确认的连接…可关闭面板以取消后续请求。"));
                FilteredConnectionClose.Receipt receipt;
                try
                {
                    receipt = await intent.RunAsync(() =>
                        batchVersion == confirmedVersion && RequireLiveOwner(false),
                        (id, cancellation) => _model.CloseConnectionAsync(session, revision, id, cancellation), action.Token);
                }
                finally
                {
                    batchCancel = null;
                    busy = false;
                    if (RequireLiveOwner())
                        tabs.IsEnabled = filter.IsEnabled = sort.IsEnabled = protocolSelector.IsEnabled = true;
                }
                if (!RequireLiveOwner()) return;
                // Refresh the true live view, even after a partial result; never
                // remove rows optimistically or replay a request on a new tab.
                await ReloadCoreAsync(null);
                if (!RequireLiveOwner(false) || batchVersion != confirmedVersion) return;
                SetBatchNotice(receipt.Complete
                    ? L.F($"已确认 {receipt.Acknowledged} 个结束请求。")
                    : L.F($"已确认 {receipt.Acknowledged} / {receipt.Requested} 个结束请求；其余未确认，不会自动重试。"));
            }
            closeFiltered.Click += async (_, _) =>
            {
                if (busy || !RequireLiveOwner(false) || current is not { } snapshot) return;
                var visible = VisibleIds();
                if (batchIntent is { } saved && saved.Matches(snapshot, filter.Text, protocol, visible))
                {
                    await (pendingRead = RunConfirmedBatchAsync(saved, batchVersion));
                    return;
                }
                InvalidateBatch();
                if (FilteredConnectionClose.TryCreate(snapshot, filter.Text, protocol, visible) is not { } intent) return;
                batchIntent = intent;
                closeFiltered.Content = L.F($"确认结束 {intent.Count} 个连接");
                SetBatchNotice(L.F($"仅针对此快照中显示的 {intent.Count} 个匹配连接。再次点击才会发出结束请求。"));
            };
            draftRule.Click += (_, _) =>
            {
                if (!RequireLiveOwner() || busy || !showApps || current is null || !_dataLoaded || !_model.LibraryViewUsable ||
                    appList.SelectedItem is not ListViewItem { Tag: string name })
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
            bool liveOpened = false;
            Action? rearmLiveRefresh = null;
            try
            {
                var refreshTimer = DispatcherQueue.CreateTimer();
                refreshTimer.IsRepeating = false;
                refreshTimer.Interval = InspectorLiveRefresh.Interval;
                bool LiveCanArm() => liveOpened && autoRefresh.IsChecked == true && _windowForeground &&
                    !_closed && !_shuttingDown && !_hiddenToTray && !IsMinimized() && RequireLiveOwner();
                bool LiveCanRead() => !busy && batchIntent is null && batchCancel is null &&
                    pendingApp is null && confirmedDraft is null &&
                    list.SelectedItem is null && appList.SelectedItem is null &&
                    filter.FocusState == FocusState.Unfocused && appFilter.FocusState == FocusState.Unfocused &&
                    sort.FocusState == FocusState.Unfocused && protocolSelector.FocusState == FocusState.Unfocused;
                var liveRefresh = new InspectorLiveRefresh(TimeProvider.System, refreshTimer.Start, refreshTimer.Stop,
                    LiveCanArm, LiveCanRead, () => ReloadAsync());
                // A platform timer/view failure must not interfere with the existing
                // manual inspector, lease retirement, or close/drain behavior.
                void LiveBoundary(Action action)
                {
                    try { action(); }
                    catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                    { System.Diagnostics.Debug.WriteLine("Inspector live refresh unavailable: " + error.GetType().Name); }
                }
                void LiveFault()
                {
                    retireAutoRefresh?.Invoke();
                    LiveBoundary(() => autoRefresh.IsEnabled = false);
                }
                void LiveTryRearm()
                {
                    try { liveRefresh.Rearm(); }
                    catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                    { LiveFault(); }
                }
                async void LiveTick(DispatcherQueueTimer sender, object args)
                {
                    try { await liveRefresh.TickAsync(); }
                    catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                    { LiveFault(); }
                }
                void LiveActivation(object sender, WindowActivatedEventArgs args) => LiveTryRearm();
                void LiveToggle(object sender, RoutedEventArgs args) => LiveTryRearm();
                retireAutoRefresh = () =>
                {
                    liveOpened = false;
                    retireAutoRefresh = null;
                    rearmLiveRefresh = null;
                    LiveBoundary(liveRefresh.Retire);
                    LiveBoundary(() => refreshTimer.Tick -= LiveTick);
                    LiveBoundary(() => Activated -= LiveActivation);
                    LiveBoundary(() => autoRefresh.Checked -= LiveToggle);
                    LiveBoundary(() => autoRefresh.Unchecked -= LiveToggle);
                };
                refreshTimer.Tick += LiveTick;
                Activated += LiveActivation;
                autoRefresh.Checked += LiveToggle;
                autoRefresh.Unchecked += LiveToggle;
                rearmLiveRefresh = LiveTryRearm;
            }
            catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
            {
                retireAutoRefresh?.Invoke();
                System.Diagnostics.Debug.WriteLine("Inspector live refresh unavailable: " + error.GetType().Name);
                try { autoRefresh.IsEnabled = false; }
                catch (Exception unavailable) when (unavailable is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
            }
            dialog.Opened += async (_, _) =>
            {
                liveOpened = true;
                rearmLiveRefresh?.Invoke();
                await ReloadAsync();
            };
            dialog.Closing += (_, _) => { retireAutoRefresh?.Invoke(); lease.Close(); };
            statusHandler = (_, _) =>
            {
                // Status events can originate on the model's worker. Capture
                // immutable ownership evidence, then use only this dialog's
                // dispatcher. A queued event cannot revive a closed dialog.
                var observed = _model.ActiveConnection;
                var changedRevision = _model.NetworkRevision;
                DispatcherQueue.TryEnqueue(() =>
                {
                    if (_closed || lease.IsClosed || lease.IsRetired || token.IsCancellationRequested) return;
                    if (lease.TryRetireIfChanged(observed, changedRevision, connected: true))
                        rowFence.RequestClear();
                    else
                        RequireLiveOwner();
                });
            };
            _model.StatusChanged += statusHandler;
            // Covers a session change between the original click and
            // subscription, without introducing a background request.
            RequireLiveOwner();
            await dialog.ShowAsync();
            lease.Close();
            if (pendingRead is { } read) await read;
            if (selectedForRoute is not { } appName || _closed || !_dataLoaded || !_model.LibraryViewUsable ||
                !lease.CanHandoff(_model.ActiveConnection, _model.NetworkRevision, _model.IsConnected)) return;
            var latest = ObservedRouteDraft.Assess(appName, ProcessNameBox.Text, _model.AppRoutes);
            if (latest != ObservedRouteDraftState.Ready && !(latest == ObservedRouteDraftState.ConfirmReplacement && replacedDraft == ProcessNameBox.Text)) return;
            var routeDraftBefore = ProcessNameBox.Text;
            var routeRevisionBefore = _routeProcessDraftRevision;
            NavigateTo("2");
            if (!RouteProcessDraftLive || ProcessNameBox.Text != routeDraftBefore || _routeProcessDraftRevision != routeRevisionBefore ||
                !lease.CanHandoff(_model.ActiveConnection, _model.NetworkRevision, _model.IsConnected)) return;
            var afterNavigation = ObservedRouteDraft.Assess(appName, ProcessNameBox.Text, _model.AppRoutes);
            if (afterNavigation != ObservedRouteDraftState.Ready &&
                !(afterNavigation == ObservedRouteDraftState.ConfirmReplacement && replacedDraft == ProcessNameBox.Text)) return;
            ProcessNameBox.Text = appName;
            var routeOwner = CaptureRouteDraftOwner();
            if (lease.CanHandoff(_model.ActiveConnection, _model.NetworkRevision, _model.IsConnected))
                QueueOwnedRouteDraftFocus(routeOwner, () => ReferenceEquals(_model.ActiveConnection, session) &&
                    _model.NetworkRevision == revision && _model.IsConnected);
            MessageText.Text = L.T("已填入进程名。选择出口后保存规则；现在尚未更改分流。");
        }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
        { if (!_closed) MessageText.Text = L.T("请先关闭当前面板，再查看连接"); }
        finally
        {
            retireAutoRefresh?.Invoke();
            if (statusHandler is not null) _model.StatusChanged -= statusHandler;
            lease.Close();
            // The controller/broker read already has its own bounded
            // deadline. Drain it before allowing a fresh inspector owner.
            try { if (pendingRead is { } read) await read; }
            catch (Exception error) when (error is OperationCanceledException or IOException or InvalidOperationException or HttpRequestException or System.Runtime.InteropServices.COMException)
            { System.Diagnostics.Debug.WriteLine("Inspector read retired: " + error.GetType().Name); }
            finally { _connectionsOpen = false; }
        }

    }

    private static IEnumerable<(ActiveAppBytes, Lazy<ListViewItem>)> BuildObservedAppRows(ConnectionSnapshot snapshot, decimal total)
    {
        if (snapshot.Apps is not { } sample) yield break;
        foreach (var app in sample.ProxyApps)
        {
            var name = app.Name ?? L.T("未识别应用");
            var part = app.ObservedSharePercent(total);
            // Freeze the same labels and share at snapshot read, but defer native
            // elements until this exact app group is visible to the current filter.
            var details = L.F($"下载 {FormatCounter(app.Download)}，上传 {FormatCounter(app.Upload)}，{app.Connections} 个连接");
            var share = part is double percent ? L.F($"占本次可见代理流量 {Math.Round(percent)}%") : null;
            yield return (app, new Lazy<ListViewItem>(() =>
            {
                var tile = new StackPanel { Spacing = 3 };
                tile.Children.Add(new TextBlock { Text = name, TextTrimming = TextTrimming.CharacterEllipsis });
                tile.Children.Add(new TextBlock { Text = details, TextWrapping = TextWrapping.Wrap, Opacity = 0.82 });
                if (part is double percentValue)
                {
                    var bar = new ProgressBar { Minimum = 0, Maximum = 100, Value = percentValue, Height = 3, Margin = new Thickness(0, 2, 0, 4) };
                    Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(bar, share!);
                    tile.Children.Add(bar);
                }
                return new ListViewItem { Content = tile, Tag = app.Name, HorizontalContentAlignment = HorizontalAlignment.Stretch };
            }, isThreadSafe: false));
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
