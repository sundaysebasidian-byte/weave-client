using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Weave.Windows.Core;
using WinPoint = global::Windows.Foundation.Point;

namespace Weave.Windows;

/// <summary>The connection page's live content, and the subscription and node tables.</summary>
public sealed partial class MainWindow
{
    private readonly TrafficSeries _traffic = new(60);
    private readonly SessionTrafficEvidence _sessionTraffic = new();
    private readonly TrafficLabelCache _trafficLabels = new();
    private readonly SubscriptionNodeHistory _history = new();
    private readonly TimeProvider _uptimeClock = TimeProvider.System;
    private long? _connectedAt; // elapsed timestamp, never wall-clock time
    private int _dashState = -1; // 0 idle, 1 connecting, 2 connected, 3 connected but unconfirmed
    private SubscriptionRecord? _shownProfile;
    private ProxyNode[] _shownNodes = Array.Empty<ProxyNode>();
    private NodeRow[] _allNodeRows = Array.Empty<NodeRow>();
    private NodeRow[]? _rankedNodeRows;
    private NodeTableOrder _nodeTableOrder = NodeTableOrder.Latency;
    private MenuFlyout? _nodeOrderMenu;
    private SubscriptionRecord? _nodeRowsProfile, _quickRowsProfile;
    private bool _nodeRowsInitialized;
    private readonly List<string> _regionCodes = new() { "*" };
    private readonly List<string> _regionLabels = new();
    private double[] _regionWidths = [];
    private MenuFlyout? _regionMenu;
    private string _regionFilter = "*";
    private string _nodeQuery = "";
    private bool _syncingQuick, _syncingChips, _importOpen;
    private DispatcherQueueTimer? _uptimeTimer, _probeRefreshTimer;
    private bool _dashboardTelemetryVisible;

    private void BuildPages()
    {
        _pageElements = new[]
        {
            new UIElement[] { ConnectPage }, new UIElement[] { SubscriptionsPage }, new UIElement[] { RoutesPanel },
            new UIElement[] { SettingsPage }, new UIElement[] { DiagnosticsPanel }, new UIElement[] { TransferPanel },
        };
        foreach (var page in _pageElements) PageMotion.Entrance(page[0], 0);
        LoadCloseBehavior();
        ContentScroll.SizeChanged += (_, _) => UpdateListHeights();
        // A deliberate interaction with the page/scrollbar supersedes an
        // unfinished automatic viewport restoration, including touch and
        // nested controls which already handled the routed input.
        ContentScroll.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler((_, _) => ReleasePageRestoreForUser()), true);
        ContentScroll.AddHandler(UIElement.PointerWheelChangedEvent, new PointerEventHandler((_, _) => ReleasePageRestoreForUser()), true);
        ContentScroll.PreviewKeyDown += (_, _) => ReleasePageRestoreForUser();
        RootGrid.Loaded += (_, _) => { UpdateCellWidths(); UpdateListHeights(); UpdateDashboard(); };
        ThemeGallery.SizeChanged += (_, _) => UpdateCellWidths();
        RouteColumns.SizeChanged += (_, _) => UpdateRouteStrands();
        ExitFlyout.Closed += (_, _) => ExitFlyout_Closed();
        ObserveEvidence();
    }

    // Four themes to a row, so the gallery always fills its card.
    private void UpdateCellWidths()
    {
        if (ThemeGallery.ActualWidth > 40 && ThemeGallery.ItemsPanelRoot is ItemsWrapGrid gallery)
        {
            int columns=ThemeGallery.ActualWidth<380?3:4;
            gallery.MaximumRowsOrColumns=columns;
            gallery.ItemWidth=Math.Floor((ThemeGallery.ActualWidth-2)/columns);
        }
    }

    // Home and the library fill the window: the thread and the two lists take whatever height is free.
    private void UpdateListHeights()
    {
        if (ContentScroll.ActualWidth > 0)
            PageStack.Width = Math.Max(0, Math.Min(1120, ContentScroll.ActualWidth - ContentScroll.Padding.Left - ContentScroll.Padding.Right));
        var room = ContentScroll.ActualHeight - ContentScroll.Padding.Top - ContentScroll.Padding.Bottom;
        if (room <= 0) return;
        ConnectPage.Height = Math.Max(HomeMinHeight, room);
        NodesPanel.Height = Math.Max(360, room);
        SubscriptionListView.MaxHeight = Math.Max(152, room - 100 - (ImportPanel.Visibility == Visibility.Visible ? 380 : 0) -
            (LibrarySearchPanel.Visibility == Visibility.Visible ? Math.Max(40, LibrarySearchPanel.ActualHeight) : 0));
    }

    private const double HomeMinHeight = 450;

    private DashboardExitSelection? _pendingDashboardExit;

    private DashboardExitView CurrentDashboardExit(bool connected, ConnectionEndpoint? endpoint, bool connecting)
    {
        var applied = _model.ResolveDashboardExit(connected, endpoint, connecting, _pendingDashboardExit);
        if (applied is { } current) return current;
        var direct = RoutingSelector.SelectedIndex == 2;
        if (!direct && _namedDefaultId is { } groupId)
            return new(DashboardExitSelection.Named(TunToggle.IsOn,SystemProxyToggle.IsOn,groupId,
                _model.NamedGroups?.Groups ?? [],_model.Subscriptions.ToArray()),DashboardExitSource.Draft);
        var empty = _dataLoaded && _model.Subscriptions.Count == 0 && !direct;
        return new(DashboardExitSelection.Draft(direct, TunToggle.IsOn, empty,
            SubscriptionComboBox.SelectedItem as SubscriptionRecord, NodeComboBox.SelectedItem as ProxyNode,
            _missingFixedNodeId is not null) with { UsesSystemProxy = SystemProxyToggle.IsOn, SubsetMemberIds = DraftGroupForDisplay() }, DashboardExitSource.Draft);
    }

    /// <summary>Repaints everything that describes the connection: headline, exit capsule, live numbers, thread. Safe to call often.</summary>
    private void UpdateDashboard()
    {
        if (!_initialized || _closed) return;
        var connecting = _connectCancellation is not null;
        var stopping = ReconnectStopStatus;
        var connected = _model.IsConnected;
        var endpoint = connected ? _model.ActiveConnection : null;
        var family = endpoint is { RequiresTun: true } ? endpoint.TunIpv6 : TunIpv6Readiness.NotRequested;
        var familyWarning = TunReadiness.StatusLabel(family);
        var state = connecting ? 1 : !connected ? 0 : _model.Health == ConnectionHealthState.Reachable ? 2 : 3;
        var view = CurrentDashboardExit(connected, endpoint, connecting);
        // The idle import action keeps its prior empty-library behavior even
        // when a saved fixed-node ID is now missing.
        var empty = view.Source == DashboardExitSource.Draft && _dataLoaded &&
            _model.Subscriptions.Count == 0 && RoutingSelector.SelectedIndex != 2;
        var exit = view.Describe(_history, L.Language);

        var showFamilyWarning = stopping is null && state is 2 or 3 && familyWarning.Length > 0;
        UpdateHeadline(state, empty, stopping, showFamilyWarning ? familyWarning : "",
            showFamilyWarning ? HeroStateText(state) + TunReadiness.StatusSuffix(family) : null);
        UpdateExitCapsule(view, exit);
        UpdateConnectButton();

        // A coalesced reconnect may keep IsConnected true while replacing the core.
        // Rates, uptime and cumulative counters belong to one actual endpoint instance.
        if (_sessionTraffic.Activate(endpoint))
        {
            _traffic.Clear();
            _connectedAt = endpoint is null ? null : _uptimeClock.GetTimestamp();
            StopUptimeTimer();
            if (endpoint is not null && _dashboardTelemetryVisible) StartUptimeTimer();
        }
        if (_dashboardTelemetryVisible) UpdateTrafficTexts(
            view.Source == DashboardExitSource.Applied ? exit.Latency : null, endpoint);

        if (state != _dashState)
        {
            var previous = _dashState;
            _dashState = state;
            // The first frame draws directly; after that the thread moves from one state to the next.
            Strand.Show(state switch { 1 => StrandState.Weaving, 2 => StrandState.Connected, 3 => StrandState.Unconfirmed, _ => StrandState.Idle },
                animate: previous != -1);
            if (state == 2 && previous == 1 && ConnectPage.Visibility != Visibility.Visible) Toast(L.F($"已连接 · {exit.Title}"), MessageKind.Success);
        }
    }

    private static void SetTrafficText(TextBlock target, string text)
    {
        if (!string.Equals(target.Text, text, StringComparison.Ordinal)) target.Text = text;
    }

    private void UpdateTrafficTexts(int? latency = null, ConnectionEndpoint? latencyEndpoint = null)
    {
        var connected = _model.IsConnected;
        var active = _model.ActiveConnection;
        var current = connected && _sessionTraffic.Endpoint is { } endpoint &&
            ReferenceEquals(endpoint, active);
        var latest = current && _traffic.Count > 0 ? _sessionTraffic.CurrentRates : null;
        var (dv, du) = _trafficLabels.Down(latest?.Down);
        SetTrafficText(DownloadValue, dv); SetTrafficText(DownloadUnit, du);
        var (uv, uu) = _trafficLabels.Up(latest?.Up);
        SetTrafficText(UploadValue, uv); SetTrafficText(UploadUnit, uu);
        var total = current ? _sessionTraffic.Total : null;
        var (sv, su) = _trafficLabels.Total(total);
        SetTrafficText(SessionValue, sv); SetTrafficText(SessionUnit, su);
        // Preserve the complete available counter without forcing the rounded
        // number to consume the unit's width. The label keeps its existing help.
        var exactBytes = _trafficLabels.Exact(current ? _sessionTraffic.Current : null);
        if (!Equals(ToolTipService.GetToolTip(SessionValue), exactBytes))
            ToolTipService.SetToolTip(SessionValue, exactBytes);
        var showLastTest = current && ReferenceEquals(latencyEndpoint, active) && latency.HasValue;
        LatencyValue.Text = showLastTest ? latency!.Value.ToString() : "—";
        LatencyUnit.Text = showLastTest ? "ms" : "";
        UptimeValue.Text = current && _connectedAt is { } since ? UptimeText(_uptimeClock.GetElapsedTime(since)) : "—";
        Chart.SetData(_traffic, Math.Max(1, _samplingSeconds), latest.HasValue);
    }

    // Sampling feeds the session series even on other pages. Only its presentation
    // is suspended. Re-entering the page paints the latest values before the next sample.
    private void SyncDashboardTelemetry()
    {
        var visible = _initialized && !_closed && !_hiddenToTray && !_minimized && _page == "0";
        // This is presentation-only: traffic sampling semantics are unchanged.
        // The thread has an independent initial visibility flag, so reconcile it
        // even if the traffic presentation's state has not changed.
        Strand?.SetPresentationVisible(visible);
        EvidenceStrand?.SetPresentationVisible(_initialized && !_closed && !_hiddenToTray && !_minimized && _page == "4");
        UpdatePainting();
        TrackHiddenMemory();
        if (_dashboardTelemetryVisible == visible) return;
        _dashboardTelemetryVisible = visible;
        if (!visible) { Chart?.ClearHover(); StopUptimeTimer(); return; }
        if (_connectedAt is not null) StartUptimeTimer();
        PaintTrafficSample();
    }

    private void PaintTrafficSample()
    {
        var connected = _model.IsConnected;
        var endpoint = connected ? _model.ActiveConnection : null;
        var view = CurrentDashboardExit(connected, endpoint, _connectCancellation is not null);
        UpdateTrafficTexts(view.Source == DashboardExitSource.Applied ? view.LastTest(_history) : null, endpoint);
    }

    private void StartUptimeTimer()
    {
        var endpoint = _sessionTraffic.Endpoint;
        if (_uptimeTimer is not null || !_dashboardTelemetryVisible || !_model.IsConnected ||
            endpoint is null || !ReferenceEquals(endpoint, _model.ActiveConnection)) return;
        var timer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromSeconds(1);
        timer.Tick += (_, _) =>
        {
            // A posted tick from a retired timer is not the next session's tick.
            if (_closed || _shuttingDown || !_dashboardTelemetryVisible || !ReferenceEquals(_uptimeTimer, timer) ||
                !_model.IsConnected || !ReferenceEquals(endpoint, _sessionTraffic.Endpoint) ||
                !ReferenceEquals(endpoint, _model.ActiveConnection) || _connectedAt is not { } since) return;
            UptimeValue.Text = UptimeText(_uptimeClock.GetElapsedTime(since));
        };
        _uptimeTimer = timer;
        timer.Start();
    }

    private void StopUptimeTimer()
    {
        var retired = _uptimeTimer;
        _uptimeTimer = null;
        retired?.Stop();
    }

    // Traffic is pushed by ConnectionSampling from a worker and marshalled here; each sample feeds the chart and the totals.
    private void ApplySample(ConnectionSample sample, int generation, ConnectionEndpoint endpoint)
    {
        if (_closed || generation != _samplingGeneration || !_model.IsConnected ||
            !ReferenceEquals(endpoint, _model.ActiveConnection) || !ReferenceEquals(endpoint, _sessionTraffic.Endpoint)) return;
        if (!_sessionTraffic.ObserveSample(endpoint, sample)) return;
        RecordTraffic(endpoint, sample.Totals);
        if (_sessionTraffic.CurrentRates is not { } rates)
        {
            // Keep history in the series, but do not paint its previous rate
            // or a hover point as "now" after a failed observation.
            if (_dashboardTelemetryVisible) PaintTrafficSample();
            return;
        }
        _traffic.Add(rates.Down, rates.Up, _samplingSeconds);
        if (_dashboardTelemetryVisible) PaintTrafficSample();
        // Back off to 10 s after three idle samples; return to 2 s as soon as traffic resumes.
        _idleTrafficSamples = sample.Down == 0 && sample.Up == 0 ? Math.Min(3, _idleTrafficSamples + 1) : 0;
        var seconds = _idleTrafficSamples >= 3 ? 10 : 2;
        if (seconds != _samplingSeconds) StartSampling(seconds);
    }

    // Preview only: a believable connected session without a core.
    private void EnterPreviewSession()
    {
        if (_model.Subscriptions.Count > 0)
        {
            SubscriptionComboBox.SelectedItem = _model.Subscriptions[0];
            NodeComboBox.SelectedItem = _model.Subscriptions[0].Nodes[0];
        }
        var syntheticSelection = DashboardExitSelection.Capture(RoutingMode.Rule, false, _model.Subscriptions.ToArray(),
            (SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Id, (NodeComboBox.SelectedItem as ProxyNode)?.Id);
        _model.EnterPreviewConnected(syntheticSelection);
        // Synthetic preview has its own explicitly seeded cumulative values.
        _sessionTraffic.Activate(_model.ActiveConnection);
        _traffic.Clear();
        _samplingSeconds = 2;
        _connectedAt = _uptimeClock.GetTimestamp() - checked(728L * _uptimeClock.TimestampFrequency);
        for (var i = 0; i < 60; i++)
        {
            var wave = 0.5 + 0.35 * Math.Sin(i / 7.0) + 0.1 * Math.Sin(i / 2.3);
            _traffic.Add((long)(wave * 2.6 * 1048576), (long)((0.3 + 0.2 * Math.Sin(i / 5.0)) * 180 * 1024), 12);
        }
        if (_model.ActiveConnection is { } previewEndpoint)
            _sessionTraffic.ObserveSample(previewEndpoint, new(true, _traffic.LastDown, _traffic.LastUp,
                new(_traffic.TotalDown, _traffic.TotalUp)));
        if (_dashboardTelemetryVisible) StartUptimeTimer();
        // Picking the exit above is setup, not a change to apply. Selection and toggle events from that setup arrive later,
        // so settle the flag again once the queue has drained.
        _settingsDirty = false;
        UpdateApplyBar();
        _observedBundle = _model.ActiveConnection; // the demo session is the baseline, not a network change
        _observedRevision = _model.NetworkRevision;
        _observedConnected = _model.IsConnected;
        _previewSettling = true;
        DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            _previewSettling = false;
            _settingsDirty = false;
            UpdateApplyBar();
        });
    }

    private bool _previewSettling;

    // ---------------------------------------------------------------- navigation

    private void NavigateTo(string page)
    {
        if (_closed || _page == page) return;
        RetireNodeContextMenu();
        RetireNodeOrderMenu();
        RetirePageRestore(); // leave an unowned outgoing viewport pending in the memory
        var visit = _pageVisits.Begin(_page, page, ContentScroll.VerticalOffset);
        foreach (var element in _pageElements[int.Parse(_page)]) element.Visibility = Visibility.Collapsed;
        _page = page;
        foreach (var element in _pageElements[int.Parse(page)]) element.Visibility = Visibility.Visible;
        UpdateNavigation();
        SyncDashboardTelemetry();
        UpdateListHeights();
        if (page == "5") PrepareTransferPage();
        var focusEmptyLibrary = page == "1" && _dataLoaded && _model.Subscriptions.Count == 0;
        // Another visit may start before this one ever owns the shared viewport.
        // Do not apply a superseded scroll or remember that viewport for its page.
        // Focus follows the live restoration, not a departed (or now populated) library.
        Action restore = () => RestorePageVisit(visit, focusEmptyLibrary);
        DispatcherQueue.TryEnqueue(() => restore());
    }

    private sealed class PageRestoreAttempt(PageVisitMemory.Visit visit, bool focusEmpty)
    {
        internal readonly PageVisitMemory.Visit Visit = visit;
        internal readonly bool FocusEmpty = focusEmpty;
        internal bool UpdatingLayout, MeasuringLayout, CallingChangeView;
        internal int LayoutChecks, UnmatchedFinalViews;
        internal double? Target;
    }

    private PageRestoreAttempt? _pageRestore;
    private const int MaxUnmatchedPageRestoreFinalViews = 4;

    private bool OwnsPageRestore(PageVisitMemory.Visit visit) =>
        !_closed && !_shuttingDown && !_hiddenToTray && !_minimized &&
        _page == visit.Page && _pageVisits.OwnsRestore(visit);

    private void RetirePageRestore(PageRestoreAttempt? expected = null)
    {
        if (_pageRestore is null || (expected is not null && !ReferenceEquals(_pageRestore, expected))) return;
        _pageRestore = null;
        PageStack.LayoutUpdated -= PageRestoreLayoutUpdated;
        ContentScroll.ViewChanged -= PageRestoreViewChanged;
    }

    private void AbandonPageRestore()
    {
        if (_pageVisits.Current is { } visit) _pageVisits.AbandonRestore(visit);
        RetirePageRestore();
    }

    private void AbandonPageRestore(PageRestoreAttempt attempt)
    {
        if (!ReferenceEquals(_pageRestore, attempt)) return;
        _pageVisits.AbandonRestore(attempt.Visit);
        RetirePageRestore(attempt);
    }

    private void ReleasePageRestoreForUser()
    {
        _pageVisits.TakeViewportForUser();
        RetirePageRestore();
    }

    private void RestorePageVisit(PageVisitMemory.Visit visit, bool focusEmptyLibrary)
    {
        if (!OwnsPageRestore(visit)) return;
        var attempt = new PageRestoreAttempt(visit, focusEmptyLibrary);
        RetirePageRestore();
        _pageRestore = attempt;
        PageStack.LayoutUpdated += PageRestoreLayoutUpdated;
        // The normal-priority dispatcher callback can precede arrange of the
        // newly visible page. ChangeView would then clamp against the previous
        // page's scrollable range. Force at most one pending layout pass for
        // the still-current visit, never for superseded rapid callbacks.
        if (ContentScroll.IsLoaded)
        {
            attempt.UpdatingLayout = true;
            try { ContentScroll.UpdateLayout(); }
            catch { AbandonPageRestore(attempt); throw; }
            finally { attempt.UpdatingLayout = false; }
        }
        ApplyMeasuredPageRestore(attempt);
    }

    private void PageRestoreLayoutUpdated(object? sender, object args)
    {
        if (_pageRestore is { } attempt) ApplyMeasuredPageRestore(attempt);
    }

    private void ApplyMeasuredPageRestore(PageRestoreAttempt attempt)
    {
        if (!ReferenceEquals(_pageRestore, attempt)) return;
        if (!OwnsPageRestore(attempt.Visit)) { AbandonPageRestore(attempt); return; }
        if (attempt.UpdatingLayout || attempt.MeasuringLayout || attempt.Target is not null) return;
        attempt.MeasuringLayout = true;
        try { ApplyMeasuredPageRestoreCore(attempt); }
        finally { attempt.MeasuringLayout = false; }
    }

    private void ApplyMeasuredPageRestoreCore(PageRestoreAttempt attempt)
    {
        var page = (FrameworkElement)_pageElements[int.Parse(attempt.Visit.Page)][0];
        if (!ContentScroll.IsLoaded || !PageStack.IsLoaded || !page.IsLoaded) return;
        var view = new PageVisitMemory.Viewport(page.ActualHeight, PageStack.ActualHeight,
            ContentScroll.ExtentHeight, ContentScroll.ViewportHeight, ContentScroll.ScrollableHeight,
            ContentScroll.Padding.Top + ContentScroll.Padding.Bottom);
        // A small bounded number of *actual layout notifications*, no timers
        // or polling, covers a further ScrollViewer extent publication after
        // UpdateLayout. Preserve the previous remembered offset on failure.
        attempt.LayoutChecks++;
        if (page.Visibility != Visibility.Visible || !ReferenceEquals(ContentScroll.Content, PageStack) ||
            !double.IsFinite(ContentScroll.ZoomFactor) || Math.Abs(ContentScroll.ZoomFactor - 1) > 0.001 ||
            !_pageVisits.TryPlanRestore(attempt.Visit, view, out var target))
        {
            if (attempt.LayoutChecks >= 3) AbandonPageRestore(attempt);
            return;
        }

        // Layout observers can synchronously reenter the UI or move to a
        // new visit. Only the still-owned, not-yet-armed attempt may write.
        if (!ReferenceEquals(_pageRestore, attempt) || !OwnsPageRestore(attempt.Visit)) return;
        PageStack.LayoutUpdated -= PageRestoreLayoutUpdated;
        attempt.Target = target;
        ContentScroll.ViewChanged += PageRestoreViewChanged;
        attempt.CallingChangeView = true;
        bool changed;
        try { changed = ContentScroll.ChangeView(null, target, null, true); }
        catch { AbandonPageRestore(attempt); throw; }
        finally { attempt.CallingChangeView = false; }
        if (!FinishPageRestore(attempt) &&
            (!changed || attempt.UnmatchedFinalViews >= MaxUnmatchedPageRestoreFinalViews))
            AbandonPageRestore(attempt);
    }

    private void PageRestoreViewChanged(object? sender, ScrollViewerViewChangedEventArgs e)
    {
        if (e.IsIntermediate || _pageRestore is not { } attempt) return;
        if (!OwnsPageRestore(attempt.Visit)) { AbandonPageRestore(attempt); return; }
        // Shared ScrollViewer final events are not tagged with their originating
        // ChangeView. An older nonmatching final must not immediately retire
        // an accepted current target. Only actual matching offset grants
        // ownership. Never issue a second ChangeView; bound unmatched finals
        // and let user input/new visit/lifecycle explicitly retire the attempt.
        if (!attempt.CallingChangeView && FinishPageRestore(attempt)) return;
        if (attempt.UnmatchedFinalViews < MaxUnmatchedPageRestoreFinalViews)
            attempt.UnmatchedFinalViews++;
        if (!attempt.CallingChangeView && attempt.UnmatchedFinalViews >= MaxUnmatchedPageRestoreFinalViews)
            AbandonPageRestore(attempt);
    }

    private bool FinishPageRestore(PageRestoreAttempt attempt)
    {
        if (!ReferenceEquals(_pageRestore, attempt) || !OwnsPageRestore(attempt.Visit) ||
            attempt.Target is not double target ||
            !_pageVisits.TryCompleteRestore(attempt.Visit, target, ContentScroll.VerticalOffset))
            return false;
        RetirePageRestore(attempt);
        if (attempt.FocusEmpty && !_closed && !_shuttingDown && !_hiddenToTray && !_minimized &&
            _pageVisits.IsCurrent(attempt.Visit) && _page == "1" && _dataLoaded && _model.Subscriptions.Count == 0)
            (_importOpen ? (Control)SubscriptionUrlBox : EmptyAddButton).Focus(FocusState.Keyboard);
        return true;
    }

    private void UpdateNavigation()
    {
        if (!_initialized) return;
        var titles = new[] { L.T("连接"), L.T("订阅"), L.T("分流"), L.T("设置"), L.T("检测"), L.T("互传") };
        var index = int.Parse(_page);
        PageTitle.Text = titles[index];
        // Home has its state as the headline.
        PageHeader.Visibility = index == 0 ? Visibility.Collapsed : Visibility.Visible;
        LibraryActions.Visibility = index == 1 ? Visibility.Visible : Visibility.Collapsed;
        RoutingActions.Visibility = index == 2 ? Visibility.Visible : Visibility.Collapsed;
        // Selection, hover and focus visuals are visual states of the nav item style; only the checked item changes here.
        new[] { Nav0, Nav1, Nav2, Nav3, Nav4, Nav5 }[index].IsChecked = true;
        UpdatePainting();
    }

    private void UpdateEmptyStates()
    {
        if (!_dataLoaded) return;
        var any = _model.Subscriptions.Count > 0;
        NodesPanel.Visibility = any ? Visibility.Visible : Visibility.Collapsed;
        SubscriptionsPanel.MaxWidth = any ? double.PositiveInfinity : 460; // alone on the page, the import card stays card-sized
        ScheduleSavedRouteSearch();
        UpdateImportSurface();
        ApplySubscriptionSearch();
        UpdateListHeights();
        if (!any) { _shownProfile = null; _shownNodes = Array.Empty<ProxyNode>(); RebuildRows(); }
        UpdateDashboard();
    }

    private void RoutingMode_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized) return;
        var direct = RoutingSelector.SelectedIndex == 2;
        SubscriptionComboBox.IsEnabled = NodeComboBox.IsEnabled = QuickNodes.IsEnabled = ExitSubscriptions.IsEnabled = ChainToggle.IsEnabled = !direct && _model.LibraryViewUsable;
        ModeExplanation.Text = RoutingSelector.SelectedIndex switch
        {
            1 => L.T("全部走默认出口（或默认链），忽略应用、域名和国内直连规则。"),
            2 => L.T("全部直连，不经过任何代理节点。隐私端口拦截仍生效。"),
            _ => L.T("应用规则 → 自订规则 → 局域网 / 国内直连 → 默认出口。"),
        };
        ToolTipService.SetToolTip(RoutingSelector, ModeExplanation.Text);
        // Rule mode is what the page shows; the other two set part of it aside, so they say so.
        ModeExplanation.Visibility = RoutingSelector.SelectedIndex is 1 or 2 ? Visibility.Visible : Visibility.Collapsed;
        RefreshDomainDraftSurface();
        UpdateConfiguredNodeHint();
        UpdateDashboard();
        MarkSettingsDirty();
    }

    private void UpdateImportSurface()
    {
        var any = _model.Subscriptions.Count > 0;
        LibraryToolsButton.Visibility = any ? Visibility.Visible : Visibility.Collapsed;
        RefreshRemoteButton.Visibility = _model.Subscriptions.Any(ProfileRefresh.CanRefresh) ? Visibility.Visible : Visibility.Collapsed;
        AddSubscriptionButton.Visibility = any && !_importOpen ? Visibility.Visible : Visibility.Collapsed;
        LibraryFirstImport.Visibility = !any && !_importOpen ? Visibility.Visible : Visibility.Collapsed;
        ImportPanel.Visibility = _importOpen ? Visibility.Visible : Visibility.Collapsed;
    }

    private void SetImportOpen(bool open)
    {
        if (open && RejectUnavailableLibrary()) return;
        _importOpen = open;
        UpdateImportSurface();
        var visit = _pageVisits.Current;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (_closed || _hiddenToTray || _minimized || !_pageVisits.IsCurrent(visit) ||
                _page != "1" || _importOpen != open) return;
            Control focus = open ? SubscriptionUrlBox : _model.Subscriptions.Count == 0 ? EmptyAddButton : AddSubscriptionButton;
            focus.Focus(FocusState.Keyboard);
        });
    }

    private void AddSubscription_Click(object sender, RoutedEventArgs e) => SetImportOpen(true);
    private void CloseImport_Click(object sender, RoutedEventArgs e) => SetImportOpen(false);
    private void LibraryTools_Click(object sender, RoutedEventArgs e) => LibraryMenu.ShowAt(LibraryToolsButton);

    // ---------------------------------------------------------------- node rows

    private static NodeRow RowFor(ProxyNode node, NodeHistory history, NodeRow? previous = null)
    {
        var (tested, last) = history.Latest(node.Id);
        var samples = history.Samples(node.Id);
        // NodeHistory owns a mutable list. Never bind that list directly to
        // an otherwise immutable row; compare its current values to the
        // previously published snapshot. Exact node references only.
        if (previous is not null && ReferenceEquals(previous.Node, node) &&
            previous.Tested == tested && previous.Delay == last && previous.Trend.Count == samples.Count)
        {
            var same = true;
            for (var i = 0; i < samples.Count; i++)
                if (previous.Trend[i] != samples[i]) { same = false; break; }
            if (same) return previous;
        }
        return new NodeRow(node, tested, last, samples.ToArray());
    }

    private void RefreshHealthRing(SubscriptionRecord record) =>
        record.SetHealthCoverage(SubscriptionHealth.MeasureCoverage(record.Nodes, _history.For(record)));

    private void RefreshHealthRings()
    {
        foreach (var record in _model.Subscriptions) RefreshHealthRing(record);
    }

    private void SyncQuickSelection()
    {
        if (QuickNodes.ItemsSource is not List<NodeRow> rows) return;
        var previous = _syncingQuick;
        _syncingQuick = true;
        try
        {
            var current = NodeComboBox.SelectedItem as ProxyNode;
            var selected = rows.FirstOrDefault(row => current is null
                ? _missingFixedNodeId is null && row.IsAuto
                : ReferenceEquals(row.Node, current));
            if (!ReferenceEquals(QuickNodes.SelectedItem, selected)) QuickNodes.SelectedItem = selected;
        }
        finally { _syncingQuick = previous; }
    }

    // ---------------------------------------------------------------- node table

    private void ShowNodes(SubscriptionRecord? profile)
    {
        if (!ReferenceEquals(_shownProfile, profile)) RetireNodeOrderMenu();
        _shownProfile = profile;
        ProviderUsageText.DataContext = profile;
        ProviderUsageText.Visibility = profile?.ProviderUsage is not null ? Visibility.Visible : Visibility.Collapsed;
        _shownNodes = profile?.Nodes.ToArray() ?? Array.Empty<ProxyNode>();
        RebuildRows();
    }

    private void RebuildRows()
    {
        var profile = _shownProfile;
        var sameOwner = _nodeRowsInitialized && ReferenceEquals(_nodeRowsProfile, profile);
        var previous = sameOwner ? _allNodeRows : Array.Empty<NodeRow>();
        var next = profile is not null ? BuildNodeRows(profile, previous) : Array.Empty<NodeRow>();
        // Catalog ownership and order determine region labels, not latency.
        // Avoid resetting native filter chips on every completed probe round.
        var sameCatalog = sameOwner && previous.Length == next.Length;
        if (sameCatalog)
            for (var i = 0; i < next.Length; i++)
                if (!ReferenceEquals(previous[i].Node, next[i].Node)) { sameCatalog = false; break; }
        if (!sameOwner || !next.AsSpan().SequenceEqual(previous))
        {
            _allNodeRows = next;
            _rankedNodeRows = null; // any changed row or new profile invalidates ranking
        }
        _nodeRowsProfile = profile;
        _nodeRowsInitialized = true;
        if (!sameCatalog) RebuildRegionChips();
        ApplyNodeFilter();
    }

    private NodeRow[] BuildNodeRows(SubscriptionRecord profile, NodeRow[] previous)
    {
        var history = _history.For(profile);
        var rows = new NodeRow[_shownNodes.Length];
        for (var i = 0; i < rows.Length; i++)
            rows[i] = RowFor(_shownNodes[i], history, i < previous.Length ? previous[i] : null);
        return rows;
    }

    private void RebuildRegionChips()
    {
        var english = L.Language == "en";
        var groups = _allNodeRows.GroupBy(row => row.Region).OrderByDescending(group => group.Count()).ThenBy(group => group.Key, StringComparer.Ordinal).ToList();
        RetireRegionMenu();
        _regionLabels.Clear();
        _regionLabels.Add($"{L.T("全部")} {_allNodeRows.Length}");
        _regionCodes.Clear();
        _regionCodes.Add("*");
        foreach (var group in groups)
        {
            _regionCodes.Add(group.Key);
            _regionLabels.Add($"{(group.Key.Length == 0 ? L.T("其他") : NodeRegion.RegionName(group.Key, english))} {group.Count()}");
        }
        RegionBar.Visibility = _allNodeRows.Length == 0 ? Visibility.Collapsed : Visibility.Visible; // "All 0" says nothing
        _regionFilter = _regionCodes[Math.Max(0, _regionCodes.IndexOf(_regionFilter))];
        _regionWidths = _regionLabels.Select(label => LabelWidth(label) + 26 + 6).ToArray(); // WeaveChipItem padding and margin
        FitRegionChips();
    }

    private double LabelWidth(string label)
    {
        RegionRuler.Text = label;
        RegionRuler.Measure(new global::Windows.Foundation.Size(double.PositiveInfinity, double.PositiveInfinity));
        return Math.Ceiling(RegionRuler.DesiredSize.Width);
    }

    // Regions beyond the row's width move into the trailing menu; that chip then names a region picked from it.
    private void FitRegionChips()
    {
        if (!_initialized || _regionWidths.Length != _regionLabels.Count || RegionBar.ActualWidth <= 0) return;
        var selected = Math.Max(0, _regionCodes.IndexOf(_regionFilter));
        var visible = ChipOverflow.Fit(_regionWidths, RegionBar.ActualWidth, selected,
            index => LabelWidth(index < 0 ? L.T("更多") : _regionLabels[index]) + 13 + 4 + 13 + 9 + 2); // MoreChip
        _syncingChips = true;
        try
        {
            var shown = _regionLabels.Take(visible).ToArray();
            if (RegionChips.ItemsSource is not string[] previous || !previous.SequenceEqual(shown)) RegionChips.ItemsSource = shown;
            RegionChips.SelectedIndex = selected < visible ? selected : -1;
        }
        finally { _syncingChips = false; }
        var hidden = selected >= visible;
        RegionMoreButton.Visibility = visible < _regionLabels.Count ? Visibility.Visible : Visibility.Collapsed;
        RegionMoreButton.Style = (Style)Application.Current.Resources[hidden ? "MoreChipSelected" : "MoreChip"];
        RegionMoreLabel.Text = hidden ? _regionLabels[selected] : L.T("更多");
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(RegionMoreButton, RegionMoreLabel.Text);
    }

    private void RegionBar_SizeChanged(object sender, SizeChangedEventArgs e)
    {
        if (e.NewSize.Width == e.PreviousSize.Width) return;
        RetireRegionMenu();
        FitRegionChips();
    }

    private void RetireRegionMenu()
    {
        var menu = _regionMenu;
        _regionMenu = null;
        if (menu is null) return;
        try { menu.Hide(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { System.Diagnostics.Debug.WriteLine("Region menu close unavailable: " + error.GetType().Name); }
    }

    private void RegionMoreButton_Click(object sender, RoutedEventArgs e)
    {
        RetireRegionMenu();
        var first = RegionChips.ItemsSource is string[] shown ? shown.Length : 0;
        if (first == 0 || first >= _regionCodes.Count) return;
        var menu = new MenuFlyout();
        for (var index = first; index < _regionCodes.Count; index++)
        {
            var code = _regionCodes[index];
            var item = new RadioMenuFlyoutItem { Text = _regionLabels[index], GroupName = "NodeRegion", IsChecked = code == _regionFilter };
            item.Click += (_, _) =>
            {
                if (!ReferenceEquals(_regionMenu, menu) || _closed) return;
                _regionMenu = null;
                SelectRegion(code);
            };
            menu.Items.Add(item);
        }
        try { _regionMenu = menu; menu.ShowAt(RegionMoreButton); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            _regionMenu = null;
            System.Diagnostics.Debug.WriteLine("Region menu unavailable: " + error.GetType().Name);
        }
    }

    private void SelectRegion(string code)
    {
        if (!_regionCodes.Contains(code)) return;
        _regionFilter = code;
        FitRegionChips();
        ApplyNodeFilter();
    }

    private void ApplyNodeFilter()
    {
        bool Matches(NodeRow row) => NodeProbePlan.MatchesFilter(row.Node!, row.Region, _regionFilter, _nodeQuery);
        NodeRow[] Rank(NodeRow[] rows) => NodeTableOrdering.Rank(rows, _nodeTableOrder,
            row => row.Node!, row => row.Tested, row => row.Delay);

        // Once requested, the full ranking is valid for every edit on this snapshot. If a
        // measurement refreshed under a narrow filter, sort just those matches, not every node.
        NodeRow[] list;
        if (_regionFilter == "*" && _nodeQuery.Length == 0)
            list = _rankedNodeRows ??= Rank(_allNodeRows);
        else if (_rankedNodeRows is { } ranked)
            list = ranked.Where(Matches).ToArray();
        else
            list = Rank(_allNodeRows.Where(Matches).ToArray());

        // NodeRow uses reference identity: changed latency/trend objects still refresh even
        // when IDs and order haven't changed. Identical searches keep containers and scroll.
        if (SubscriptionNodesList.ItemsSource is not NodeRow[] previous || !list.AsSpan().SequenceEqual(previous))
            SubscriptionNodesList.ItemsSource = list;
        RetireNodeContextIfChanged();
        UpdateNodeOrderControl();
        UpdateFilteredProbeButton();
        NodeFilterEmpty.Visibility = _allNodeRows.Length > 0 && list.Length == 0 &&
            (_nodeQuery.Length > 0 || _regionFilter != "*") ? Visibility.Visible : Visibility.Collapsed;
        SyncVisibleNodeExit();
        if (list.Length == 0 && _nodeQuery.Length == 0 && _regionFilter == "*" && string.IsNullOrEmpty(NodeTestText.Text))
            NodeTestText.Text = ((UiText)Application.Current.Resources["UiText"]).SelectASubscriptionToViewItsNodes;
        else if (list.Length > 0 && NodeTestText.Text == ((UiText)Application.Current.Resources["UiText"]).SelectASubscriptionToViewItsNodes) NodeTestText.Text = "";
    }

    private void UpdateNodeOrderControl()
    {
        if (!_initialized) return;
        var visible = _allNodeRows.Length > 0 && _shownProfile is not null;
        NodeOrderButton.Visibility = visible ? Visibility.Visible : Visibility.Collapsed;
        NodeOrderButton.IsEnabled = visible && _model.LibraryViewUsable;
        var label = NodeTableOrdering.Label(_nodeTableOrder, L.Language);
        NodeOrderLabel.Text = label;
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(NodeOrderButton, L.F($"节点排序：{label}"));
        var help = L.T("待测优先显示上次失败和未测节点；这是历史结果。排序不改变出口，也不会发起测试。");
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetHelpText(NodeOrderButton, help);
        ToolTipService.SetToolTip(NodeOrderButton, help);
    }

    private void RetireNodeOrderMenu()
    {
        RetireRegionMenu();
        var menu = _nodeOrderMenu;
        _nodeOrderMenu = null;
        if (menu is null) return;
        try { menu.Hide(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { System.Diagnostics.Debug.WriteLine("Node sort menu close unavailable: " + error.GetType().Name); }
    }

    private void NodeOrderButton_Click(object sender, RoutedEventArgs e)
    {
        if (!CanChangeLibraryView() || !_initialized || _hiddenToTray || _minimized ||
            _shownProfile is not { } owner || !ReferenceEquals(owner, SubscriptionComboBox.SelectedItem) ||
            _allNodeRows.Length == 0) return;
        var visit = _pageVisits.Current;
        RetireNodeOrderMenu();
        var menu = new MenuFlyout();
        foreach (var choice in Enum.GetValues<NodeTableOrder>())
        {
            var item = new RadioMenuFlyoutItem { Text = NodeTableOrdering.Label(choice, L.Language),
                GroupName = "NodeTableOrder", IsChecked = choice == _nodeTableOrder };
            item.Click += (_, _) =>
            {
                if (!ReferenceEquals(_nodeOrderMenu, menu) || !CanChangeLibraryView() ||
                    _hiddenToTray || _minimized || !_pageVisits.IsCurrent(visit) ||
                    !ReferenceEquals(_shownProfile, owner) || !ReferenceEquals(SubscriptionComboBox.SelectedItem, owner) ||
                    _allNodeRows.Length == 0) return;
                _nodeOrderMenu = null; // consume before rebuilding the list
                if (_nodeTableOrder == choice) return;
                _nodeTableOrder = choice;
                _rankedNodeRows = null;
                ApplyNodeFilter(); // original exact current exit and frozen probe cohort stay owned
            };
            menu.Items.Add(item);
        }
        menu.Closed += (_, _) => DispatcherQueue.TryEnqueue(() =>
        {
            if (ReferenceEquals(_nodeOrderMenu, menu)) _nodeOrderMenu = null;
        });
        try { _nodeOrderMenu = menu; menu.ShowAt(NodeOrderButton); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            if (ReferenceEquals(_nodeOrderMenu, menu)) _nodeOrderMenu = null;
            System.Diagnostics.Debug.WriteLine("Node sort menu unavailable: " + error.GetType().Name);
        }
    }

    private bool NodeFilterActive => _regionFilter != "*" || _nodeQuery.Length != 0;

    private void UpdateFilteredProbeButton()
    {
        if (!_initialized) return;
        var count = SubscriptionNodesList.ItemsSource is NodeRow[] rows ? rows.Length : 0;
        var shown = NodeFilterActive && count > 0 && _shownProfile is not null &&
            ReferenceEquals(_shownProfile, SubscriptionComboBox.SelectedItem);
        TestFilteredNodesButton.Visibility = shown ? Visibility.Visible : Visibility.Collapsed;
        TestFilteredNodesButton.IsEnabled = shown && _model.LibraryViewUsable &&
            _nodeProbeCancellation is null && _diagnosticsCancellation is null;
        if (!shown) return;
        var title = L.F($"测试筛选节点（{count}）");
        TestFilteredNodesButton.Content = title;
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(TestFilteredNodesButton, title);
    }

    private void RegionChips_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_syncingChips || RegionChips.SelectedIndex < 0 || RegionChips.SelectedIndex >= _regionCodes.Count) return;
        SelectRegion(_regionCodes[RegionChips.SelectedIndex]);
    }

    private void ClearNodeFilters_Click(object sender, RoutedEventArgs e)
    {
        _regionFilter = "*";
        FitRegionChips();
        if (NodeSearchBox.Text.Length == 0) ApplyNodeFilter();
        else NodeSearchBox.Text = "";
        NodeSearchBox.Focus(FocusState.Programmatic);
    }

    private void NodeSearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        _nodeQuery = NodeSearchBox.Text.Trim();
        ApplyNodeFilter();
    }

    private void RefreshRowLanguage()
    {
        foreach (var row in _allNodeRows) row.RefreshLanguage();
        if (QuickNodes.ItemsSource is IEnumerable<NodeRow> quick) foreach (var row in quick) row.RefreshLanguage();
        RetireNodeOrderMenu();
        RebuildRegionChips();
        UpdateNodeOrderControl();
        UpdateFilteredProbeButton();
        UpdateConfiguredNodeHint();
    }

    // Delayed UI work belongs to the exact probe run that requested it.
    // A dispatched older Tick must not consume/rebind a newer row list.
    private Func<bool>? _probeRefreshCurrent;

    private void RetireProbeRefresh()
    {
        var timer = _probeRefreshTimer;
        _probeRefreshTimer = null;
        _probeRefreshCurrent = null;
        if (timer is null) return;
        try { timer.Tick -= ProbeRefreshTick; }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { System.Diagnostics.Debug.WriteLine("Node refresh timer detach unavailable: " + error.GetType().Name); }
        try { timer.Stop(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { System.Diagnostics.Debug.WriteLine("Node refresh timer stop unavailable: " + error.GetType().Name); }
    }

    private void ScheduleProbeRefresh(Func<bool> current)
    {
        if (_closed || _shuttingDown || !current()) return;
        // If a tick is already queued, keep coalescing that exact run.
        if (_probeRefreshTimer is not null && ReferenceEquals(_probeRefreshCurrent, current)) return;
        RetireProbeRefresh();
        var timer = DispatcherQueue.CreateTimer();
        timer.IsRepeating = false;
        timer.Interval = TimeSpan.FromMilliseconds(180);
        _probeRefreshTimer = timer;
        _probeRefreshCurrent = current;
        try
        {
            timer.Tick += ProbeRefreshTick;
            timer.Start();
        }
        catch
        {
            // This exact timer never became a valid pending owner.
            // Retire before propagating the original native start failure.
            try { RetireProbeRefresh(); }
            catch (Exception cleanup) { System.Diagnostics.Debug.WriteLine("Node refresh timer cleanup unavailable: " + cleanup.GetType().Name); }
            throw;
        }
    }

    private void ProbeRefreshTick(DispatcherQueueTimer sender, object args)
    {
        if (!ReferenceEquals(_probeRefreshTimer, sender) || _probeRefreshCurrent is not { } owner) return;
        FlushOwnedProbeRefresh(owner);
    }

    private void FlushOwnedProbeRefresh(Func<bool> owner)
    {
        if (_probeRefreshTimer is null || !ReferenceEquals(owner, _probeRefreshCurrent)) return;
        RetireProbeRefresh();
        if (_closed || _shuttingDown || !owner()) return;
        FlushProbeRefresh();
    }

    private void FlushProbeRefresh()
    {
        if (_closed || _shuttingDown) return;
        RebuildRows();
        RefreshQuickNodes();
        UpdateDashboard();
    }

    private long _qualityEpoch;
    private NodeQualityReportSnapshot? _qualityReport;
    private bool _qualityReportOpen;
    private Action? _retireQualityView;

    private bool QualityReportStillCurrent(NodeQualityReportSnapshot report)
    {
        if (_closed || _shuttingDown) return false;
        var revision = _model.NetworkRevision;
        return report.Matches(_model.ActiveConnection, SubscriptionComboBox.SelectedItem as SubscriptionRecord,
            revision, _model.IsConnected, _model.IsCurrentProfileReference(report.Profile),
            _model.CanProbeSubscription(report.Endpoint, report.Profile), _model.LibraryViewUsable) &&
            EvidenceStillCurrent(report.Endpoint, revision) && _model.LibraryViewUsable;
    }

    private void SetQualityReportButton(bool enabled)
    {
        try { NodeQualityReportButton.IsEnabled = enabled; }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { System.Diagnostics.Debug.WriteLine("Quality report button unavailable: " + error.GetType().Name); }
    }

    private void RetireQualityReport()
    {
        _qualityReport = null;
        var retire = _retireQualityView;
        _retireQualityView = null; // once, even if clearing native content reenters a status callback
        SetQualityReportButton(false);
        retire?.Invoke();
    }

    private void RetireQualityReportIfChanged()
    {
        if (_qualityReport is { } report && !QualityReportStillCurrent(report)) RetireQualityReport();
    }

    private void ClearQualityReport()
    {
        ++_qualityEpoch;
        RetireQualityReport();
        RetireProbeRefresh();
        NodeTestText.Text = "";
        // Changing the selected catalog retires the existing node operation,
        // not the independent network diagnostics owner. Do not keep probing
        // a previous selection until an entire round eventually returns.
        if (_nodeProbeCancellation is { IsCancellationRequested: false } running) CancelProbe(running);
    }

    private async void ShowNodeQualityReport_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _qualityReportOpen || _qualityReport is not { } snapshot) return;
        _qualityReportOpen = true; // claim before checking native state, constructing or opening a control
        try
        {
            if (!QualityReportStillCurrent(snapshot)) { RetireQualityReport(); return; }
            SetQualityReportButton(false);
            var heading = L.T("节点质量排行");
            var context = new TextBlock { Text = snapshot.Describe(L.Language), TextWrapping = TextWrapping.Wrap };
            var report = new ListView { ItemsSource = snapshot.RowText(L.Language),
                SelectionMode = ListViewSelectionMode.None, MaxHeight = 320 };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(report, heading);
            var content = new StackPanel { Spacing = 12 };
            content.Children.Add(context);
            content.Children.Add(report);
            var dialog = new ContentDialog { Title = heading, Content = content, CloseButtonText = L.T("关闭面板"),
                DefaultButton = ContentDialogButton.Close, XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme };
            _retireQualityView = () =>
            {
                // No new data or action is available in a retired report.
                // Clearing this exact view also works if another modal cannot
                // open or native Hide is unavailable until the open transition.
                try
                {
                    context.Text = L.T("排行所属的网络、连接或订阅已变化。旧结果已清除；关闭后重新测速。");
                    report.ItemsSource = null;
                }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                {
                    // A native UI failure must never target an unrelated dialog.
                    System.Diagnostics.Debug.WriteLine("Quality report retirement unavailable: " + error.GetType().Name);
                    try { dialog.Hide(); }
                    catch (Exception hideError) when (hideError is InvalidOperationException or System.Runtime.InteropServices.COMException)
                    { System.Diagnostics.Debug.WriteLine("Quality report close unavailable: " + hideError.GetType().Name); }
                }
            };
            if (!ReferenceEquals(_qualityReport, snapshot) || !QualityReportStillCurrent(snapshot))
            { RetireQualityReport(); return; }
            await dialog.ShowAsync();
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            if (!_closed && !_shuttingDown)
            {
                try
                {
                    if (QualityReportStillCurrent(snapshot))
                        MessageText.Text = L.T("请先关闭当前面板，再查看节点排行。");
                }
                catch (Exception messageError) when (messageError is InvalidOperationException or System.Runtime.InteropServices.COMException)
                { RetireQualityReport(); }
            }
        }
        finally
        {
            _retireQualityView = null;
            _qualityReportOpen = false;
            if (!_closed && !_shuttingDown)
            {
                try
                {
                    RetireQualityReportIfChanged();
                    SetQualityReportButton(_qualityReport is not null);
                }
                catch (Exception stateError) when (stateError is InvalidOperationException or System.Runtime.InteropServices.COMException)
                { RetireQualityReport(); }
            }
        }
    }

    private async void TestNodes_Click(object sender, RoutedEventArgs e) => await RunNodeQualityAsync(filtered: false);
    private async void TestFilteredNodes_Click(object sender, RoutedEventArgs e) => await RunNodeQualityAsync(filtered: true);

    private async Task RunNodeQualityAsync(bool filtered)
    {
        if (_closed || _shuttingDown || _nodeProbeCancellation is not null || _diagnosticsCancellation is not null) return;
        if (_busy) { Toast(L.T("操作正在进行，请稍候或按 Esc 取消。"), MessageKind.Warning); return; }
        if (_model.ActiveConnection is not { } bundle || !_model.IsConnected ||
            SubscriptionComboBox.SelectedItem is not SubscriptionRecord record)
        { MessageText.Text = L.T("请先连接，再测试当前订阅节点"); return; }
        if (!_model.LibraryViewUsable) { MessageText.Text = L.T("订阅列表尚未就绪，请稍后重试。"); return; }
        if (!_model.IsCurrentProfileReference(record) || !_model.CanProbeSubscription(bundle, record))
        {
            MessageText.Text = L.T(bundle.ProviderNodeCounts.ContainsKey("provider-" + record.Id)
                ? "当前订阅版本不在已连接的会话中。请重新连接后再测速。"
                : "此订阅不在当前会话中。请先选择它并重新连接，再测试节点；直连模式不加载订阅。");
            return;
        }
        IEnumerable<ProxyNode?>? visible = filtered && NodeFilterActive &&
            ReferenceEquals(_shownProfile, record) && SubscriptionNodesList.ItemsSource is NodeRow[] matches
            ? matches.Select(row => row.Node) : null;
        var plan = NodeProbePlan.Create(record, filtered, visible, _regionFilter, _nodeQuery, out var planFailure);
        if (plan is null)
        {
            NodeTestText.Text = L.T(planFailure == NodeProbePlanFailure.InvalidCatalog
                ? "订阅节点标识不唯一，无法安全测速。"
                : planFailure == NodeProbePlanFailure.Empty ? "没有可测速的节点。" : "筛选或订阅已变化，请重新选择后测速。");
            return;
        }
        string scope(string text) => plan.Filtered ? plan.Describe(L.Language) + "\n" + text : text;
        await RunActionAsync(async () =>
        {
            using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
            _nodeProbeCancellation = cancellation;
            UpdateProbeControls();
            var stamp = new NodeQualityRunStamp(++_qualityEpoch, _model.NetworkRevision);
            bool current() => !_shuttingDown && _model.LibraryViewUsable && _qualityEpoch == stamp.RequestGeneration &&
                ReferenceEquals(record, SubscriptionComboBox.SelectedItem) && _model.IsCurrentProfileReference(record) &&
                _model.CanProbeSubscription(bundle, record) && EvidenceStillCurrent(bundle, stamp.NetworkRevision);
            // Stable delegate identity per run; the callback never acquires
            // a different active profile, endpoint or network revision.
            Func<bool> refreshCurrent = current;
            NodeProbeProgress? progress = null;
            try
            {
                var nodes = plan.Nodes;
                var history = _history.For(record);
                if (!ReferenceEquals(_shownProfile, record)) ShowNodes(record);
                var prefix = MihomoConfigBuilder.NodePrefix(record.Id);
                var byName = nodes.ToLookup(node => prefix + node.RawName, StringComparer.Ordinal);

                var queue = DispatcherQueue;
                void ShowProgress(int completed, int total)
                {
                    if (_closed || _shuttingDown || cancellation.IsCancellationRequested || !current()) return;
                    var text = scope(L.F($"测速进度 {completed} / {total} 次尝试"));
                    if (NodeTestText.Text != text) NodeTestText.Text = text;
                }
                bool QueueProgress(Action action)
                {
                    try { return queue.TryEnqueue(() => action()); }
                    catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                    { return false; }
                }
                var activeProgress = new NodeProbeProgress(checked(byName.Count * NodeQualityMatrix.RoundsPerNode), QueueProgress, ShowProgress);
                progress = activeProgress;
                ShowProgress(0, activeProgress.Total);
                async Task<int?> ProbeOwnedAsync(string name, CancellationToken token)
                {
                    // Worker-only model reads, never read a XAML control here.
                    // Stop queueing the stale round even before its status
                    // event gets to the dispatcher. Model independently fences
                    // the actual controller call and its completed evidence.
                    bool SameRuntime() => ReferenceEquals(bundle, _model.ActiveConnection) &&
                        _model.NetworkRevision == stamp.NetworkRevision;
                    if (!SameRuntime()) cancellation.Cancel();
                    token.ThrowIfCancellationRequested();
                    var delay = await ReadQualityDelayAsync(_model.ProbeNodeAsync, bundle, record, name, stamp.NetworkRevision, token).ConfigureAwait(false);
                    if (!SameRuntime()) cancellation.Cancel();
                    token.ThrowIfCancellationRequested();
                    return delay;
                }

                var rounds = new List<IReadOnlyDictionary<string, int?>>(NodeQualityMatrix.RoundsPerNode);
                for (int round = 0; round < NodeQualityMatrix.RoundsPerNode; round++)
                {
                    cancellation.Token.ThrowIfCancellationRequested();
                    if (!current()) return;
                    var results = await ConnectionSampling.ProbeNodesAsync(byName.Select(group => group.Key),
                        ProbeOwnedAsync, cancellation.Token, 3, (_, _) => activeProgress.Report());
                    cancellation.Token.ThrowIfCancellationRequested();
                    if (!current()) return;
                    rounds.Add(results);
                    // The node ID is local to this exact published profile, not globally unique.
                    foreach (var entry in results)
                        foreach (var node in byName[entry.Key]) history.Record(node.Id, entry.Value);
                    // Coverage is accepted historical evidence for this exact
                    // profile, not a delayed projection of the current selection.
                    // Record and publish it together while this run is current.
                    // The slower row redraw may then safely retire on navigation.
                    RefreshHealthRing(record);
                    ScheduleProbeRefresh(refreshCurrent);
                }
                activeProgress.Close(); // queued progress can no longer replace the terminal presentation
                if (activeProgress.Completed != activeProgress.Total)
                    throw new InvalidOperationException(L.T("测速尝试未完整确认，请重新测试。"));
                FlushOwnedProbeRefresh(refreshCurrent);
                var observations = byName.Select(group => new NodeQualityProbe(group.Key,
                    group.First().DisplayName, group.First().Protocol,
                    rounds.Select(round => round[group.Key]).ToArray())).ToArray();
                // One controller identity cannot substantiate two catalog rows.
                var rows = NodeQualityMatrix.BuildCompleted(nodes.Select(node => prefix + node.RawName).ToArray(),
                    observations, stamp, new NodeQualityRunStamp(_qualityEpoch, _model.NetworkRevision), cancellation.Token);
                if (!current() || cancellation.IsCancellationRequested) return;
                if (rows is null)
                {
                    NodeTestText.Text = scope(L.Language == "en"
                        ? "Could not rank this run. The last complete report is unchanged."
                        : "本轮无法生成排行，上一份完整报告不变。");
                    return;
                }
                var completed = new NodeQualityReportSnapshot(bundle, record, stamp.NetworkRevision, DateTimeOffset.UtcNow, rows, plan);
                if (!current() || cancellation.IsCancellationRequested || !QualityReportStillCurrent(completed)) return;
                _qualityReport = completed;
                SetQualityReportButton(!_qualityReportOpen);
                NodeTestText.Text = scope(L.F($"已测 {nodes.Count} 个，最后一轮响应 {nodes.Count(node => history.Latest(node.Id).Last.HasValue)} 个。点击节点可选为默认出口，重新连接后生效。"));
            }
            catch (OperationCanceledException) when (cancellation.IsCancellationRequested)
            {
                progress?.Close();
                // Keep whatever complete rounds were recorded, but identify a
                // stopped attempt only while its own selection/revision is current.
                if (!_closed && !_shuttingDown && current() && progress is { } stopped)
                    NodeTestText.Text = scope(L.F($"测速已取消，完成 {stopped.Completed} / {stopped.Total} 次尝试。"));
            }
            catch
            {
                progress?.Close();
                if (!_closed && !_shuttingDown && current() && progress is { } incomplete)
                    NodeTestText.Text = scope(L.F($"测速未完成，完成 {incomplete.Completed} / {incomplete.Total} 次尝试。"));
                throw;
            }
            finally
            {
                progress?.Close();
                _nodeProbeCancellation = null;
                if (!_closed && !_shuttingDown) UpdateProbeControls();
            }
        });
    }

    private static async Task<int?> ReadQualityDelayAsync(
        Func<ConnectionEndpoint, SubscriptionRecord, string, long, CancellationToken, Task<int?>> probe, ConnectionEndpoint bundle,
        SubscriptionRecord record, string name, long revision, CancellationToken token)
    {
        try { return await probe(bundle, record, name, revision, token); }
        catch (Exception error) when (error is HttpRequestException or OperationCanceledException or System.Text.Json.JsonException or IOException)
        { token.ThrowIfCancellationRequested(); return null; }
    }

    // ---------------------------------------------------------------- subscriptions

    private async void DeleteSelectedSubscriptions_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        var selected = SubscriptionListView.SelectedItems.Cast<SubscriptionRecord>().ToArray();
        if (selected.Length == 0) { MessageText.Text = L.T("请先选择要删除的订阅"); return; }
        var dialog = new ContentDialog
        {
            Title = selected.Length == 1 ? L.T("删除订阅？") : L.F($"删除 {selected.Length} 份订阅？"),
            Content = selected.Length == 1 ? L.F($"将从本机删除“{selected[0].Name}”及其加密内容。") : L.F($"将从本机删除 {selected.Length} 份订阅及其加密内容。"),
            PrimaryButtonText = L.T("删除"), CloseButtonText = L.T("取消"),
            XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme, DefaultButton = ContentDialogButton.Close,
        };
        if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
        // The DPAPI write runs on a worker; the collection is updated back on this (UI) context. RunActionAsync locks the
        // subscription list while it runs, so a repeat click cannot queue a second delete.
        await RunActionAsync(async () =>
        {
            var outcome = await _model.RemoveReviewedBatchAsync(selected, _lifetime.Token);
            // After the atomic write only, retire this batch's history and
            // refresh details. No implicit first-provider/automatic-exit swap:
            // the model's replacement notifications preserve exact choices.
            outcome = outcome.RefreshDetails(() =>
            {
                foreach (var record in selected)
                {
                    _history.Forget(record);
                }
                RefreshQuickNodes();
            });
            var deleted = outcome.CommittedAdds;
            if (outcome.Presentation == ArchivePresentation.LibraryReopenRequired)
                Toast(L.F($"已删除 {deleted} 份订阅。列表未完整刷新，请退出并重新打开 Weave。"), MessageKind.Error);
            else if (outcome.Presentation == ArchivePresentation.DetailsRefreshFailed)
                Toast(L.F($"已删除 {deleted} 份订阅。部分显示信息未刷新，无需重复删除。"), MessageKind.Warning);
            else
                Toast(_model.IsConnected
                    ? L.F($"已删除 {deleted} 份订阅。当前连接不变，重新连接后生效。")
                    : L.F($"已删除 {deleted} 份订阅。"), MessageKind.Success);
        });
    }

    // ---------------------------------------------------------------- capture (CI and local layout review only)

    private async void CapturePreviewIfRequested(object sender, RoutedEventArgs e)
    {
        // Explicit render capture, never enabled during normal use.
        var path = Environment.GetEnvironmentVariable("WEAVE_UI_CAPTURE");
        if (string.IsNullOrEmpty(path)) return;
        try { await CapturePreviewAsync(path); }
        catch (Exception error)
        {
            try { App.RecordStartupFailure(new InvalidOperationException($"Preview capture failed: {path}", error)); }
            finally { Environment.Exit(1); }
        }
    }

    // Every region stays reachable at any width: as a whole chip, or in the menu whose chip then names it.
    private void CheckRegionChips()
    {
        void Require(bool condition, string message)
        {
            if (!condition) throw new InvalidOperationException(message);
        }
        void Inside(FrameworkElement chip, string what)
        {
            var left = chip.TransformToVisual(RegionBar).TransformPoint(new WinPoint()).X;
            Require(chip.ActualWidth > 20 && left > -1 && left + chip.ActualWidth <= RegionBar.ActualWidth + 1,
                $"Region chip clipped: {what} at {left:F0}, {chip.ActualWidth:F0} wide in {RegionBar.ActualWidth:F0}");
        }
        foreach (var code in new[] { _regionCodes[^1], "*" })
        {
            SelectRegion(code);
            RootGrid.UpdateLayout();
            var visible = RegionChips.Items.Count;
            for (var index = 0; index < visible; index++)
                Inside((FrameworkElement)RegionChips.ContainerFromIndex(index), _regionLabels[index]);
            Require((visible < _regionCodes.Count) == (RegionMoreButton.Visibility == Visibility.Visible), "Hidden regions have no menu.");
            if (visible < _regionCodes.Count) Inside(RegionMoreButton, RegionMoreLabel.Text);
            var selected = _regionCodes.IndexOf(code);
            Require(selected < visible ? RegionChips.SelectedIndex == selected : RegionMoreLabel.Text == _regionLabels[selected], "The chosen region is not shown.");
            Require(((NodeRow[])SubscriptionNodesList.ItemsSource).All(row => code == "*" || row.Region == code), "The chosen region did not filter the nodes.");
        }
    }

    private async Task CapturePreviewAsync(string path)
    {
        await _dataReady.Task;
#if WEAVE_CHART_MEASUREMENTS
        if (_page == "0" && Environment.GetEnvironmentVariable("WEAVE_CHART_SAMPLE") == "1"
            && !string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT")) && !_model.IsConnected)
        {
            RootGrid.UpdateLayout();
            Chart.MeasureFixture(path);
        }
#endif
        await CheckInteractionsAsync(path);
        await CheckLibrarySurfaceAsync(path);
        if (_page == "4" && Environment.GetEnvironmentVariable("WEAVE_PREVIEW_DIAGNOSTICS") == "1")
        {
            // Synthetic evidence exclusively for layout review; no requests or user data.
            DiagnosticResults.ItemsSource = new[] {
                new ProbeResult("代理出口 IPv4", "8.8.8.8"),
                new ProbeResult("Google", "", 28, 204),
                new ProbeResult("ChatGPT", "", 145, 403),
                new ProbeResult("X", "域名解析失败", Failure: ProbeFailure.Dns),
            };
            DiagnosticProgress.Text = "CI · synthetic layout fixture";
        }
        if (_page == "4" && Environment.GetEnvironmentVariable("WEAVE_PREVIEW_DIAGNOSTICS") == "shared-exit")
        {
            if (string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT")))
                throw new InvalidOperationException("Shared-exit acceptance requires isolated data.");
            if (_model.IsConnected) throw new InvalidOperationException("Preview must remain disconnected.");
            // Exercise the real button's consent and disconnected guards. No networking is requested.
            DiagnosticConsent.IsChecked = false;
            RunDiagnostics_Click(this, new RoutedEventArgs());
            if (MessageText.Text != L.T("请先允许本次检测访问测试网站")) throw new InvalidOperationException("Consent guard not displayed.");
            DiagnosticConsent.IsChecked = true;
            RunDiagnostics_Click(this, new RoutedEventArgs());
            DiagnosticConsent.IsChecked = false;
            if (MessageText.Text != L.T("请先连接代理")) throw new InvalidOperationException("Disconnected guard not displayed.");
            MessageClose_Click(this, new RoutedEventArgs());
            var rows = new DiagnosticResultList();
            rows.Record(new("代理出口 IPv4", "连接超时", Failure: ProbeFailure.Timeout));
            rows.Record(new("代理出口 IPv6", "连接超时", Failure: ProbeFailure.Timeout));
            rows.Record(new("Google", "", 24, 200));
            rows.Record(new("YouTube", "", 18, 200));
            DiagnosticResults.ItemsSource = rows;
            DiagnosticProgress.Text = NetworkDiagnostics.CompletionText(rows);
            RootGrid.UpdateLayout();
            var summaryAt = DiagnosticProgress.TransformToVisual(ContentScroll).TransformPoint(new WinPoint());
            if (rows[2].EndpointVerified || !rows[3].EndpointVerified ||
                DiagnosticProgress.Visibility != Visibility.Visible || DiagnosticProgress.ActualHeight < 18 ||
                summaryAt.X < -1 || summaryAt.X + DiagnosticProgress.ActualWidth > ContentScroll.ActualWidth + 1)
                throw new InvalidOperationException("Diagnostic evidence was incorrect, hidden or clipped.");
            File.WriteAllText(path + ".diagnostics.txt",
                $"Consent and disconnected guards passed; Google 200 unconfirmed, YouTube 200 confirmed. Summary rendered {DiagnosticProgress.ActualWidth:F0}x{DiagnosticProgress.ActualHeight:F0}.\n{DiagnosticProgress.Text}");
        }
        await Task.Delay(1500);
        var compactLayout = RootGrid.ActualWidth < CompactLayoutThreshold;
        if (compactLayout != (Environment.GetEnvironmentVariable("WEAVE_PREVIEW_COMPACT") == "1"))
            throw new InvalidOperationException($"Window width {RootGrid.ActualWidth:F0} is on the wrong side of the {CompactLayoutThreshold:F0} px layout threshold");
        var origin = new WinPoint();
        foreach (var button in new[] { Nav0, Nav1, Nav2, Nav4, Nav5, Nav3 })
        {
            var at = button.TransformToVisual(RootGrid).TransformPoint(origin);
            var railWidth = RootGrid.ActualWidth < IconRailThreshold ? 46 : 172;
            if (Math.Abs(button.ActualWidth - railWidth) > 1 || Math.Abs(button.ActualHeight - 46) > 1)
                throw new InvalidOperationException($"Navigation item has the wrong size: {button.Name} {button.ActualWidth:F1}x{button.ActualHeight:F1}");
            if (at.X < 0 || at.X + button.ActualWidth > SidebarSurface.ActualWidth + 1)
                throw new InvalidOperationException("Navigation item is clipped: " + button.Name);
        }
        if (_page == "0")
        {
            foreach (var part in new FrameworkElement[] { HomeHeader, HeroState, Strand, ExitCapsule, ExitButton, ConnectButton })
            {
                var at = part.TransformToVisual(ContentScroll).TransformPoint(origin);
                if (part.ActualWidth < 40 || at.X < -1 || at.X + part.ActualWidth > ContentScroll.ActualWidth + 1)
                    throw new InvalidOperationException("Home element is clipped horizontally: " + part.Name);
            }
            // The one button is always reachable without scrolling, except in a window shorter than the page can shrink.
            var capsule = ExitCapsule.TransformToVisual(ContentScroll).TransformPoint(origin).Y + ExitCapsule.ActualHeight;
            if (ContentScroll.ActualHeight >= HomeMinHeight + 40 && capsule > ContentScroll.ActualHeight + 1)
                throw new InvalidOperationException($"Exit capsule is below the window: {capsule:F0} of {ContentScroll.ActualHeight:F0}");
        }
        if (_page == "1" && _regionCodes.Count > 1) { CheckRegionChips(); await Task.Delay(200); } // let the list render again before the picture
        if (Environment.GetEnvironmentVariable("WEAVE_PREVIEW_SWITCH_LANGUAGE") == "1")
        {
            var initialLanguage = L.Language;
            var targetLanguage = initialLanguage == "en" ? "zh-CN" : "en";
            var page = _page;
            var mode = RoutingSelector.SelectedIndex;
            var dns = DnsSelector.SelectedIndex;
            var subscription = SubscriptionComboBox.SelectedItem;
            var node = NodeComboBox.SelectedItem;
            var titleKey = new[] { "连接", "订阅", "分流", "设置", "检测", "互传" }[int.Parse(page)];

            void AssertLocalized(string language)
            {
                // "Home" in the rail is independent of the "Connect" content headline.
                if (L.Language != language || RootGrid.Language != language ||
                    NavLabel0.Text != L.Translate("连接",language) || PageTitle.Text != L.Translate(titleKey,language) ||
                    ManualWindowsUpdateButton.Content as string != L.Translate("检查更新",language))
                    throw new InvalidOperationException("Live language switch did not render navigation and update labels for " + language);
            }

            AssertLocalized(initialLanguage);
            LanguageSelector.SelectedIndex = targetLanguage == "en" ? 1 : 0;
            await Task.Delay(150);
            AssertLocalized(targetLanguage);
            if (_page != page || mode != RoutingSelector.SelectedIndex || dns != DnsSelector.SelectedIndex ||
                !ReferenceEquals(subscription, SubscriptionComboBox.SelectedItem) || !ReferenceEquals(node, NodeComboBox.SelectedItem))
                throw new InvalidOperationException("Live language switch changed the page or network selection");
        }
        // Element sizes next to the picture, so a layout review can read numbers as well as look.
        var layout = new System.Text.StringBuilder();
        foreach (var (name, element) in new (string, FrameworkElement)[] {
            ("RootGrid", RootGrid), ("ContentScroll", ContentScroll), ("PageStack", PageStack), ("ConnectPage", ConnectPage),
            ("HomeHeader", HomeHeader), ("Strand", Strand), ("HeroState", HeroState), ("HomeMetrics", HomeMetrics), ("Chart", Chart),
            ("ExitCapsule", ExitCapsule), ("ConnectionNote", ConnectionNote), ("NodesPanel", NodesPanel), ("SubscriptionsPage", SubscriptionsPage),
            ("SettingsPage", SettingsPage), ("ThemeGallery", ThemeGallery), ("RoutesPanel", RoutesPanel), ("DiagnosticsPanel", DiagnosticsPanel),
            ("TransferPanel", TransferPanel) })
        {
            var where = element.Visibility == Visibility.Visible ? element.TransformToVisual(ContentScroll).TransformPoint(origin) : origin;
            layout.AppendLine($"{name}: {element.ActualWidth:F0}x{element.ActualHeight:F0} at {where.X:F0},{where.Y:F0} desired {element.DesiredSize.Width:F0}x{element.DesiredSize.Height:F0} {(element.Visibility == Visibility.Visible ? "" : "(hidden)")}");
        }
        File.WriteAllText(path + ".layout.txt", layout.ToString());
        Strand.Settle();
        RootGrid.UpdateLayout();
        var bitmap = new Microsoft.UI.Xaml.Media.Imaging.RenderTargetBitmap();
        await bitmap.RenderAsync(RootGrid, (int)(RootGrid.ActualWidth * 2), (int)(RootGrid.ActualHeight * 2));
        var buffer = await bitmap.GetPixelsAsync();
        using var reader = global::Windows.Storage.Streams.DataReader.FromBuffer(buffer);
        var pixels = new byte[buffer.Length];
        reader.ReadBytes(pixels);
        var folder = await global::Windows.Storage.StorageFolder.GetFolderFromPathAsync(Path.GetDirectoryName(path)!);
        var file = await folder.CreateFileAsync(Path.GetFileName(path), global::Windows.Storage.CreationCollisionOption.ReplaceExisting);
        using var stream = await file.OpenAsync(global::Windows.Storage.FileAccessMode.ReadWrite);
        var encoder = await global::Windows.Graphics.Imaging.BitmapEncoder.CreateAsync(global::Windows.Graphics.Imaging.BitmapEncoder.PngEncoderId, stream);
        encoder.SetPixelData(global::Windows.Graphics.Imaging.BitmapPixelFormat.Bgra8, global::Windows.Graphics.Imaging.BitmapAlphaMode.Premultiplied, (uint)bitmap.PixelWidth, (uint)bitmap.PixelHeight, 96, 96, pixels);
        await encoder.FlushAsync();
        File.WriteAllText(path + ".ready", "rendered");
    }
}
