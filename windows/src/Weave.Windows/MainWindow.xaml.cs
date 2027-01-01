using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Weave.Windows.Core;
using WinRT.Interop;
using WinColor = global::Windows.UI.Color;

namespace Weave.Windows;

public sealed partial class MainWindow : Window
{
    private readonly WeaveAppModel _model = new();
    private RouteTargetLabelProjection? _routeLabels;
    private readonly CancellationTokenSource _lifetime = new();
    private readonly CoalescedUiRefresh _statusRefresh;
    private readonly CoalescedOwnedDispatch<ConnectionEndpoint> _networkEventDispatch;
    private bool _busy;
    private bool _subscriptionEditDialogOpen;
    private bool _initialized;
    private string _page = "0";
    private readonly PageVisitMemory _pageVisits = new();
    private bool _closed;
    private bool _shuttingDown;
    private bool _shutdownComplete;
    private CancellationTokenSource? _nodeProbeCancellation;
    private CancellationTokenSource? _diagnosticsCancellation;
    private CancellationTokenSource? _operationCancellation;
    private CancellationTokenSource? _connectCancellation;
    private CancellationTokenSource? _networkCancellation;
    private CancellationTokenSource? _samplingCancellation;
    private ConnectionEndpoint? _samplingEndpoint;
    private int _samplingGeneration;
    private int _samplingSeconds;
    private int _idleTrafficSamples;
    private bool _minimized;
    private TrayIcon? _tray;
    private bool _windowForeground;
    private bool _hiddenToTray;
    private bool _dataLoaded;
    private bool _initialReadRunning;
    private readonly DomainRuleDraft _domainDraft = new();
    private readonly UnresolvedChainSelection _unresolvedChain = new();
    private Preferences? _lastPreferenceView;
    private Microsoft.UI.Dispatching.DispatcherQueueTimer? _preferenceSaveTimer;
    private DnsPreferenceSelection _savedDnsPreference = new((int)DnsProfile.Privacy, "");
    private readonly TaskCompletionSource _dataReady = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private bool _settingsDirty;
    private Style? _accentReceiveStyle;
    private UIElement[][] _pageElements = Array.Empty<UIElement[]>();
    private ConnectionEndpoint? _observedBundle;
    private long _observedRevision;
    private bool _observedConnected;
    private bool _diagnosticsHistorical;
    private DiagnosticRunState _diagnosticRunState;
    private DateTimeOffset? _diagnosticsMeasuredAt;
    private readonly string _themePath = Path.Combine(AppPaths.DataRoot, "appearance.txt");
    // Ctrl+1..6 follow the sidebar order, not the page numbers.
    private static readonly string[] AcceleratorPages = { "0", "2", "1", "5", "4", "3" };
    // AdaptiveTrigger in MainWindow.xaml switches to the compact layout below this many effective pixels of client width.
    // The preview window's outer width includes ~16 px of frame, so 640 lands at ~624 and stays under the threshold.
    private const double CompactLayoutThreshold = 720;
    private const double CompactPreviewWidth = 640;
    // Below this the rail shows only its icons.
    private const double IconRailThreshold = 960;

    public MainWindow()
    {
        LoadLanguage();
        InitializeComponent();
        CustomDnsBox.BringIntoViewRequested += CustomDnsBox_BringIntoViewRequested;
        DomainRulesBox.BringIntoViewRequested += DomainRulesBox_BringIntoViewRequested;
        DomainRulesBox.GotFocus += (_, _) => DomainEditorGotFocus();
        DomainRulesBox.LostFocus += (_, _) => DomainEditorLostFocus();
        DomainRulesBox.TextChanging += (_, _) => RetireDomainRevealIfInputChanged();
        RoutingSelector.SelectionChanged += (_, _) => RetireDomainRevealIfInputChanged();
        CustomDnsBox.GotFocus += (_, _) => DnsValidationEditorGotFocus();
        CustomDnsBox.LostFocus += (_, _) => DnsValidationEditorLostFocus();
        // TextChanging observes real draft edits synchronously, before a
        // delayed TextChanged notification can arrive after validation.
        CustomDnsBox.TextChanging += (_, _) => RetireDnsRevealIfInputChanged();
        ProcessNameBox.TextChanging += (_, _) =>
        {
            _routeProcessDraftRevision = unchecked(_routeProcessDraftRevision + 1);
            _routeDraftFocus = null;
        };
        // A deliberate new user input supersedes deferred automatic focus,
        // even if the editor has not yet acquired it.
        RootGrid.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler((_, _) => { _dnsValidationReveal = null; _domainEditorReveal = null; _routeDraftFocus = null; }), true);
        RootGrid.AddHandler(UIElement.PointerWheelChangedEvent, new PointerEventHandler((_, _) => { _domainEditorReveal = null; _routeDraftFocus = null; }), true);
        RootGrid.PreviewKeyDown += (_, _) => { _dnsValidationReveal = null; _domainEditorReveal = null; _routeDraftFocus = null; };
        _routeLabels = new(_model.Subscriptions, _model.AppRoutes,
            () => _dataLoaded && _model.LibraryViewUsable,
            work => DispatcherQueue.TryEnqueue(() => { if (!_closed) work(); }),
            () => { if (!_closed) Toast(L.T("分流出口标签未能刷新。请打开规则核对。"), MessageKind.Warning); },
            presentationCommitted: ScheduleSavedRouteSearch, namedGroups: () => _model.NamedGroups?.Groups);
        InitializeChrome();
        BuildPages();
        _accentReceiveStyle = ReceiveButton.Style;
        // Once a preview is waiting, its confirm button is the card's primary action; "receive" steps back to a quiet one.
        ReceiveConfirmArea.RegisterPropertyChangedCallback(UIElement.VisibilityProperty, (_, _) =>
        {
            if (ReceiveConfirmArea.Visibility == Visibility.Visible) ReceiveButton.Style = (Style)Application.Current.Resources["QuietPillButton"];
            else ReceiveButton.Style = _accentReceiveStyle;
        });
        // Lines that only exist while they have text must not leave an empty gap in their card's stack.
        foreach (var line in new TextBlock[] { DiagnosticEvidenceText, DiagnosticProgress, NodeTestText, ShareCode })
        {
            var target = line;
            void Sync() => target.Visibility = string.IsNullOrEmpty(target.Text) ? Visibility.Collapsed : Visibility.Visible;
            target.RegisterPropertyChangedCallback(TextBlock.TextProperty, (_, _) => Sync());
            Sync();
        }
        ObserveMessages();
        _initialized = true;
        RootGrid.Loaded += CapturePreviewIfRequested;
        var area = Microsoft.UI.Windowing.DisplayArea.GetFromWindowId(AppWindow.Id, Microsoft.UI.Windowing.DisplayAreaFallback.Primary).WorkArea;
        var scale = Math.Max(1, GetDpiForWindow(WindowNative.GetWindowHandle(this)) / 96.0);
        AppWindow.Resize(new global::Windows.Graphics.SizeInt32(Math.Min((int)(1280 * scale), area.Width - 40), Math.Min((int)(860 * scale), area.Height - 60)));
        if (Environment.GetEnvironmentVariable("WEAVE_PREVIEW_WIDE") == "1")
            AppWindow.Resize(new global::Windows.Graphics.SizeInt32((int)(1400 * scale), (int)(900 * scale)));
        if (Environment.GetEnvironmentVariable("WEAVE_PREVIEW_COMPACT") == "1")
            AppWindow.Resize(new global::Windows.Graphics.SizeInt32((int)(CompactPreviewWidth * scale), (int)(760 * scale)));
        // Outer width in effective pixels, to reproduce a given screen (a 1024 px display gives ~968 of client width).
        if (int.TryParse(Environment.GetEnvironmentVariable("WEAVE_PREVIEW_WIDTH"), out var previewWidth) && previewWidth is >= 400 and <= 3000)
            AppWindow.Resize(new global::Windows.Graphics.SizeInt32((int)(previewWidth * scale), (int)(780 * scale)));
        // Connecting is disabled until the encrypted library has been read (see InitializeDataAsync).
        ConnectButton.IsEnabled = false;
        _statusRefresh = new(work => DispatcherQueue.TryEnqueue(() => work()), () => { if (!_closed) UpdateStatus(); });
        _model.StatusChanged += ModelStatusChanged;
        _model.CoreLost += (_, _) => DispatcherQueue.TryEnqueue(CoreLost);
        _networkEventDispatch = new(work =>
        {
            try { return DispatcherQueue.TryEnqueue(() => work()); }
            catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
            { System.Diagnostics.Debug.WriteLine("Network event dispatcher unavailable: " + error.GetType().Name); return false; }
        }, ScheduleNetworkCheck);
        _model.SubscriptionReplacing += CaptureReplacementChoices;
        _model.SubscriptionReplaced += RestoreReplacementChoices;
        _model.Subscriptions.CollectionChanged += (_, _) => { UpdateEmptyStates(); ScheduleFailedRefreshSurface(); };
        _model.Subscriptions.CollectionChanged += (_, _) => ScheduleRouteCatalogRefresh();
        _model.AppRoutes.CollectionChanged += (_, _) => UpdateEmptyStates();
        InitializeAppearanceControls();
        LanguageSelector.SelectedIndex = L.Language == "en" ? 1 : 0;
        RootGrid.Language = L.Language;
        RoutingSelector.ItemsSource = new[] { L.T("规则"), L.T("全局"), L.T("直连") };
        RoutingSelector.SelectedIndex = 0;
        DnsSelector.ItemsSource = new[] { L.T("加密 DNS"), L.T("广告过滤"), L.T("家庭过滤"), L.T("自订 DNS") };
        DnsSelector.SelectedIndex = 0;
        StrategySelector.ItemsSource = StrategyNames();
        StrategySelector.SelectedIndex = 0;
        SubscriptionComboBox.ItemsSource = _model.Subscriptions;
        SubscriptionListView.ItemsSource = _model.Subscriptions;
        ChainSubscription.ItemsSource = _model.Subscriptions;
        ExitSubscriptions.ItemsSource = _model.Subscriptions;
        ShareSubscriptions.ItemsSource = _model.Subscriptions;
        RouteTargetModeComboBox.ItemsSource = new[] { L.T("自动测速"), L.T("固定节点"), L.T("直连"), L.T("阻止"), L.T("策略组") };
        RouteNamedGroupComboBox.Header = L.T("策略组");
        RouteTargetModeComboBox.SelectedIndex = 0;
        LoadAndApplyAppearance();
        LoadDailySettings();

        Closed += MainWindow_Closed;
        _tray = new TrayIcon(WindowNative.GetWindowHandle(this),
            CurrentTrayState,
            () => DispatcherQueue.TryEnqueue(ShowFromTray),
            state => DispatcherQueue.TryEnqueue(() => TrayToggleConnection(state)),
            () => DispatcherQueue.TryEnqueue(async () => await ShutdownAsync(closeWindow: true)),
            QueueNetworkCheck,
            EndWindowsSession,
            message => DispatcherQueue.TryEnqueue(() => { if (TryShowFromTray()) Toast(message, MessageKind.Warning); }),
            state => DispatcherQueue.TryEnqueue(() => TrayQuickExit(state)),
            state => DispatcherQueue.TryEnqueue(() => TrayApplyDraft(state)));
        System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged += NetworkAddressChanged;
        AppWindow.Closing += async (_, args) =>
        {
            if (_shutdownComplete) return;
            args.Cancel = true;
            _dnsValidationReveal = null;
            _domainEditorReveal = null;
            AbandonPageRestore();
            RetireNodeOrderMenu();
            if (_closeToTray && _tray?.Available == true && !_shuttingDown && !InstallerRequiresWindowExit()) { _hiddenToTray = true; StopSampling(suspendRates: true); SyncDashboardTelemetry(); AppWindow.Hide(); return; }
            await ShutdownAsync(closeWindow: true);
        };
        // Minimising pauses sampling; restoring (which activates the window) resumes it.
        AppWindow.Changed += (_, _) =>
        {
            var minimized = IsMinimized();
            if (minimized == _minimized) return;
            _minimized = minimized;
            if (minimized) { _dnsValidationReveal = null; _domainEditorReveal = null; AbandonPageRestore(); RetireNodeOrderMenu(); }
            DispatcherQueue.TryEnqueue(UpdateSampling);
        };
        Activated += (_, args) =>
        {
            _windowForeground = args.WindowActivationState != WindowActivationState.Deactivated;
            if (args.WindowActivationState == WindowActivationState.Deactivated) { _dnsValidationReveal = null; _domainEditorReveal = null; AbandonPageRestore(); }
            if (!_closed) UpdateSampling();
        };
        UpdateStatus();
        UpdateNavigation();
        if (int.TryParse(Environment.GetEnvironmentVariable("WEAVE_PREVIEW_PAGE"), out var previewPage) && previewPage is >= 0 and <= 5)
            NavigateTo(previewPage.ToString());
        _ = InitializeDataAsync();
    }

    // Registry recovery and the encrypted vault are read on a worker; selections and preferences are restored here.
    private async void RetryInitialRead_Click(object sender, RoutedEventArgs e) => await InitializeDataAsync();

    private async Task InitializeDataAsync()
    {
        if (_closed || _dataLoaded || _initialReadRunning) return;
        _initialReadRunning = true;
        RetryInitialReadButton.IsEnabled = false;
        try
        {
            try { await _model.LoadAsync(_lifetime.Token); }
            catch (OperationCanceledException) { return; }
            catch (Exception)
            {
                if (!_closed)
                {
                    RouteReadWarning.Visibility = Visibility.Visible;
                    MessageText.Text = L.T("本地配置读取失败，原文件已保留。请在分流页重试读取。");
                }
                return;
            }
            if (_closed) return;
            if (PreviewFixtures.Demo && _model.Subscriptions.Count == 0)
            {
                _model.AddPreviewSubscriptions(PreviewFixtures.Subscriptions());
                PreviewFixtures.SeedHistory(_history, _model.Subscriptions);
            }
            if (_model.Subscriptions.Count > 0)
            {
                SubscriptionComboBox.SelectedIndex = 0;
                RefreshRouteSubscriptions();
                RouteSubscriptionComboBox.SelectedIndex = 0;
                SubscriptionListView.SelectedItem = _model.Subscriptions[0]; // also fills the node table
            }
            if (!TryLoadPreferences())
            {
                RouteReadWarning.Visibility = Visibility.Visible;
                MessageText.Text = L.T("本地配置读取失败，原文件已保留。请在分流页重试读取。");
                return;
            }
            // Compare later automatic saves with what was actually displayed after a
            // successful load, not with the raw file or defaults from before restore.
            _lastPreferenceView = ReadPreferenceControls();
            // The displayed view is trimmed for change detection; retain the
            // exact saved DNS value separately so an unrelated save cannot
            // silently rewrite or activate a legacy invalid custom value.
            _savedDnsPreference = new(_lastPreferenceView.Dns,
                _model.InitialPreferences?.CustomDns ?? _lastPreferenceView.CustomDns);
            _dataLoaded = true;
            InitializeScheduledSubscriptionChecks();
            InitializeBackupFolder();
            InitializeTrafficDiary();
            SubscriptionsPanel.IsEnabled = NodesPanel.IsEnabled = ReceiveButton.IsEnabled = ShareStartButton.IsEnabled = true;
            DomainRulesBox.IsEnabled = DomainRuleSaveButton.IsEnabled = true;
            RouteReadWarning.Visibility = Visibility.Collapsed;
            RouteSaveButton.IsEnabled = ChooseExecutableButton.IsEnabled = true;
            ConnectButton.IsEnabled = !_busy;
            RefreshHealthRings();
            UpdateEmptyStates();
            RefreshServices();
            UpdateSettingDetails();
            if (_page == "5") PrepareTransferPage();
            if (PreviewFixtures.Connected) EnterPreviewSession();
            UpdateStatus();
            ConnectOnOpen();
        }
        finally
        {
            _initialReadRunning = false;
            if (!_closed) RetryInitialReadButton.IsEnabled = !_dataLoaded;
            _dataReady.TrySetResult(); // capture/diagnostics may also report a failed attempt
        }
    }

    private void SubscriptionComboBox_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized || _replacingChoices is not null) return;
        RetireNodeContextMenu();
        RetireNodeOrderMenu();
        ClearQualityReport();
        NodeComboBox.ItemsSource = (SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Nodes;
        NodeComboBox.SelectedItem = null;
        _missingFixedNodeId = null;
        if (SubscriptionComboBox.SelectedItem is not null) _missingSubscriptionId = null;
        NodeComboBox.PlaceholderText = L.T("自动选择 · 最低延迟");
        RefreshQuickNodes();
        UpdateDashboard();
        UpdateDefaultGroupDetail();
        MarkSettingsDirty();
        // Keep the library highlight in step when the subscription is picked on the connect page.
        if (SubscriptionComboBox.SelectedItem is SubscriptionRecord picked)
        {
            if (_activatingLibraryExit)
            {
                if (!ReferenceEquals(_shownProfile, picked)) ShowNodes(picked);
            }
            else SyncVisibleLibraryExit(picked);
        }
        else
        {
            if (_shownProfile is not null) ShowNodes(null);
            UpdateSubscriptionSearchLabels();
        }
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern uint GetDpiForWindow(IntPtr hwnd);

    private void SubscriptionListView_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized || _applyingSubscriptionSearch || _syncingLibraryActions || _replacingChoices is not null) return;
        // Native selection (including right-click and range changes) is just
        // the management batch. Item activation owns any configured exit edit.
        UpdateSubscriptionSearchLabels();
    }

    private bool _routeCatalogRefreshQueued;

    private void ScheduleRouteCatalogRefresh()
    {
        if (_closed || _routeCatalogRefreshQueued) return;
        _routeCatalogRefreshQueued = DispatcherQueue.TryEnqueue(() =>
        {
            _routeCatalogRefreshQueued = false;
            if (_closed || !_dataLoaded) return;
            RefreshRouteSubscriptions();
            RefreshServices();
        });
    }

    private SubscriptionRecord? RouteProfile =>
        (RouteSubscriptionComboBox.SelectedItem as SavedRouteEditor.Choice<SubscriptionRecord>)?.Value;
    private ProxyNode? RouteNode =>
        (RouteNodeComboBox.SelectedItem as SavedRouteEditor.Choice<ProxyNode>)?.Value;

    private void RefreshRouteSubscriptions()
    {
        var profile = RouteProfile;
        var node = RouteNode;
        var choices = SavedRouteEditor.SubscriptionChoices(_model.Subscriptions);
        RouteSubscriptionComboBox.ItemsSource = choices;
        RouteSubscriptionComboBox.SelectedItem = choices.FirstOrDefault(c => ReferenceEquals(c.Value, profile));
        FillRouteNodes(ReferenceEquals(RouteProfile, profile) ? node : null);
    }

    private void FillRouteNodes(ProxyNode? selected)
    {
        if (RouteTargetModeComboBox.SelectedIndex != 1)
        {
            RouteNodeComboBox.ItemsSource = null;
            return;
        }
        var choices = SavedRouteEditor.NodeChoices(RouteProfile?.Nodes ?? []);
        RouteNodeComboBox.ItemsSource = choices;
        RouteNodeComboBox.SelectedItem = choices.FirstOrDefault(c => ReferenceEquals(c.Value, selected));
    }

    private void RouteSubscriptionComboBox_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized) return;
        FillRouteNodes(null);
    }

    private void RouteTargetModeComboBox_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized) return;
        var mode = RouteTargetModeComboBox.SelectedIndex;
        RouteNodeComboBox.IsEnabled = mode == 1;
        RouteSubscriptionComboBox.IsEnabled = mode is 0 or 1;
        var named = mode == 4;
        RouteTargetDetails.Visibility = mode is 0 or 1 or 4 ? Visibility.Visible : Visibility.Collapsed;
        RouteNodeComboBox.Visibility = mode == 1 ? Visibility.Visible : Visibility.Collapsed;
        RouteNodeOptionsGrid.InvalidateMeasure();
        var nodeVisibility = mode is 0 or 1 ? Visibility.Visible : Visibility.Collapsed;
        var groupVisibility = named ? Visibility.Visible : Visibility.Collapsed;
        if (RouteNodeOptionsGrid.Visibility != nodeVisibility || RouteNamedGroupComboBox.Visibility != groupVisibility)
        {
            // Keep the policy group selector in its own stable Grid slot.
            RouteNodeOptionsGrid.Visibility = nodeVisibility;
            RouteNamedGroupComboBox.Visibility = groupVisibility;
            RouteTargetDetails.InvalidateMeasure();
            RouteEditor.InvalidateMeasure();
        }
        RefreshRouteNamedGroupChoices();
        FillRouteNodes(null);
    }

    private async void AddRouteButton_Click(object sender, RoutedEventArgs e)
    {
        if (!_dataLoaded)
        {
            MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。");
            return;
        }
        await RunActionAsync(async () =>
        {
            var mode = RouteTargetModeComboBox.SelectedIndex;
            if (!SavedRouteEditor.TryTarget(mode, RouteProfile, RouteNode, _model.Subscriptions, out var target,
                (RouteNamedGroupComboBox.SelectedItem as SavedRouteEditor.Choice<NamedExitGroup>)?.Value, _model.NamedGroups?.Groups))
                throw new InvalidDataException(L.T(mode == 4 ? "请选择有效的策略组" : "自动或固定节点分流需要先选择订阅；固定节点还需要选择节点"));
            var processName = ProcessNameBox.Text.Trim();
            await _model.AddOrReplaceRouteAsync(new WindowsAppRoute
            {
                ProcessName = processName,
                DisplayName = processName,
                Target = target,
            });
            MarkSettingsDirty();
            MessageText.Text = L.F($"已保存 {processName} 的分流规则；重新连接后生效");
        });
    }

    private async void DeleteRouteButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || _shuttingDown || _hiddenToTray || _minimized || !_dataLoaded ||
            _page != "2" || RejectUnavailableLibrary() || sender is not Button { Tag: WindowsAppRoute row }) return;
        var visit = _pageVisits.Current;
        bool OwnsRow() => !_closed && !_shuttingDown && !_hiddenToTray && !_minimized && _dataLoaded &&
            _page == "2" && _pageVisits.IsCurrent(visit) && _model.LibraryViewUsable &&
            CanDeleteSavedRoute(row);
        if (!OwnsRow()) { ScheduleSavedRouteSearch(); Toast(L.T("当前规则已变化，未删除。请重新选择。"), MessageKind.Warning); return; }
        await RunActionAsync(async () =>
        {
            if (!OwnsRow()) return;
            if (!await _model.RemoveExactRouteAsync(row))
            {
                Toast(L.T("当前规则已变化，未删除。请重新选择。"), MessageKind.Warning);
                return;
            }
            MarkSettingsDirty();
            MessageText.Text = L.F($"已删除 {row.ProcessName} 的分流规则；重新连接后生效");
        });
    }

    private void ProcessNameBox_KeyDown(object sender, KeyRoutedEventArgs e) => SubmitOnEnter(e, () => AddRouteButton_Click(sender, e));
    private void SubscriptionUrlBox_KeyDown(object sender, KeyRoutedEventArgs e) => SubmitOnEnter(e, () => ImportUrlButton_Click(sender, e));
    private void ReceiveCode_KeyDown(object sender, KeyRoutedEventArgs e) => SubmitOnEnter(e, () => ReceiveLan_Click(sender, e));
    private static void SubmitOnEnter(KeyRoutedEventArgs e, Action submit)
    {
        if (e.Key != global::Windows.System.VirtualKey.Enter) return;
        e.Handled = true;
        submit();
    }

    private async void ImportTextButton_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        await RunCancellableAsync(token => ImportClipboardTextWithDetailsAsync(
            SubscriptionNameBox.Text, SubscriptionTextBox.Text, token, updateGlobalDetails: false));
    }

    private async void ImportUrlButton_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        await RunCancellableAsync(async token =>
        {
            await ImportAndSelectNewAsync(() => _model.ImportUrlWithReceiptAsync(
                SubscriptionNameBox.Text, SubscriptionUrlBox.Text, token,
                (before, after) => ConfirmSubscriptionReplacementAsync(before, after, token)));
        });
    }

    private async void ImportFileButton_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        await RunCancellableAsync(async token =>
        {
            var path = DesktopFilePicker.Open(WindowNative.GetWindowHandle(this));
            if (path is null)
            {
                return;
            }

            if (Path.GetExtension(path).Equals(".zip", StringComparison.OrdinalIgnoreCase))
            {
                await PreviewProviderArchiveAsync(path, token);
                return;
            }
            if (Path.GetExtension(path).Equals(".weavebackup", StringComparison.OrdinalIgnoreCase))
            {
                await RestoreBackupAsync(path, token);
                return;
            }
            await ImportAndSelectNewAsync(() => _model.ImportFileWithReceiptAsync(SubscriptionNameBox.Text, path, token,
                (before, after) => ConfirmSubscriptionReplacementAsync(before, after, token)));
        });
    }

    private async void ConnectButton_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || TryCancelReconnectStop()) return;
        if (_connectCancellation is not null) { _connectCancellation.Cancel(); return; }
        if (CancelRetry()) return;
        if (_busy) return;
        if (_model.IsConnected)
        {
            await DisconnectFromUserAsync();
            return;
        }

        await ConnectTransitionAsync(reconnect: false);
    }

    private Task DisconnectFromUserAsync()
    {
        ClearTimedDisconnect();
        return RunActionAsync(async () =>
        {
            await _model.DisconnectAsync();
            MessageText.Text = L.T("已停止本地内核。请确认系统网络已恢复。");
            UpdateStatus();
        });
    }

    private async Task RunActionAsync(Func<Task> action)
    {
        if (_closed) return;
        if (_busy) { Toast(L.T("操作正在进行，请稍候或按 Esc 取消。"), MessageKind.Warning); return; }
        _busy = true;
        SyncNamedGroupAvailability();
        BusyBar.Visibility = Visibility.Visible;
        ConnectButton.IsEnabled = ShareStartButton.IsEnabled = false;
        ImportPanel.IsEnabled = false;
        RoutesPanel.IsEnabled = false;
        SubscriptionsPanel.IsEnabled = false;
        try
        {
            ScheduleFailedRefreshSurface();
            await action();
        }
        catch (OperationCanceledException)
        {
            Toast(L.T("操作已取消或超时。连接超时请检查核心服务及防火墙；订阅超时请检查当前网络。"), MessageKind.Warning);
        }
        catch (SubscriptionHttpFailureException error)
        {
            Toast(error.Failure.Describe(L.Language), MessageKind.Warning);
        }
        catch (HttpRequestException)
        {
            Toast(L.T("网络请求失败，请检查连接与订阅地址。未展示原始请求地址，以保护订阅凭据。"), MessageKind.Error);
        }
        catch (Exception exception)
        {
            Toast(exception.Message, MessageKind.Error);
        }
        finally
        {
            _busy = false;
            BusyBar.Visibility = Visibility.Collapsed;
            ConnectButton.IsEnabled = _model.IsConnected || (_dataLoaded && _model.LibraryViewUsable);
            ImportPanel.IsEnabled = _dataLoaded && _model.LibraryViewUsable;
            RoutesPanel.IsEnabled = _dataLoaded && _model.LibraryViewUsable;
            SubscriptionsPanel.IsEnabled = ShareStartButton.IsEnabled = _dataLoaded && _model.LibraryViewUsable;
            if (!_closed) { UpdateStatus(); ScheduleFailedRefreshSurface(); }
        }

        UpdateStatus();
    }

    // Imports, transfers and other cancellable work share one token that Esc and window close both cancel.
    private Task RunCancellableAsync(Func<CancellationToken, Task> action) => RunActionAsync(async () =>
    {
        using var operation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        var ticket = new OperationCancellationTicket(operation);
        _operationCancellation = operation;
        _operationCancelTicket = ticket;
        try
        {
            // Optional affordance failure must not abort the requested action.
            try { PresentOperationCancellation(ticket); }
            catch(Exception) { /* Escape still owns the exact token. */ }
            await action(operation.Token);
        }
        catch (OperationCanceledException) when (ticket.IsRequested)
        {
            // The actual action observed cancellation. Do not present any
            // prior acknowledged save as undone; an unrelated timeout still
            // follows the existing RunActionAsync warning path.
            if (!_closed && !_shuttingDown)
                Toast(L.T("操作已取消；先前已确认的更改保持不变。"), MessageKind.Info);
        }
        finally
        {
            _operationCancellation = null;
            try { RetireOperationCancellation(ticket); }
            catch(Exception) { /* A retired ticket cannot authorize a later token. */ }
            // Never dispose a source while its asynchronous cancellation
            // callbacks are running, even if the actual operation settled.
            if(!await ticket.DrainAsync())
                System.Diagnostics.Debug.WriteLine("Generic operation cancellation callback failed.");
        }
    });

    private void ModelStatusChanged(object? sender, EventArgs args) => _statusRefresh.Request();

    private void UpdateStatus()
    {
        _routeLabels?.RefreshTrust();
        UpdateAutomaticMemberPanel();
        if (!ReferenceEquals(_observedBundle, _model.ActiveConnection) || _observedRevision != _model.NetworkRevision ||
            _observedConnected != _model.IsConnected)
        {
            ClearQualityReport();
            CancelActiveProbe();
            RetirePrivacyIfChanged();
            if (DiagnosticResults.ItemsSource is not null) _diagnosticsHistorical = true;
            if (SubscriptionNodesList.ItemsSource is NodeRow[] rows && rows.Any(row => row.Tested))
            {
                ShowNodes(SubscriptionComboBox.SelectedItem as SubscriptionRecord);
                NodeTestText.Text = L.T("网络已变化，请重新测速");
            }
            _observedBundle = _model.ActiveConnection;
            _observedRevision = _model.NetworkRevision;
            _observedConnected = _model.IsConnected;
        }
        RetireQualityReportIfChanged(); // also retires an unavailable library, even without a new network revision
        RetireProxySnapshotIfChanged();
        RetireNodeContextIfChanged();
        DiagnosticEvidenceText.Text = _diagnosticsHistorical ? L.T("历史结果：网络或节点已变化，请重新检测") :
            _diagnosticRunState == DiagnosticRunState.Incomplete ? L.T("检测未完成") :
            _diagnosticsMeasuredAt is { } measured ? L.T("检测时间") + " · " + measured.ToString("g", L.Language == "en" ? System.Globalization.CultureInfo.GetCultureInfo("en-US") : System.Globalization.CultureInfo.GetCultureInfo("zh-CN")) : "";
        if (_reconnectStopCancellation is { } stop) ConnectButton.IsEnabled = !stop.IsCancellationRequested;
        if (!_model.IsConnected) _settingsDirty = false;
        UpdateDashboard();
        UpdateApplyBar();
        RefreshDomainDraftSurface();
        UpdateSampling();
        UpdateReceiveActions();
        UpdateLibraryViewHold();
        // Cheap state-only refresh: do not rebuild group catalogs on status ticks.
        SyncNamedGroupAvailability();
        _tray?.SetTip("Weave · " + (ReconnectStopStatus ?? _model.Status));
    }

    // Changes made while connected take effect on the next connection; offer to apply them in one click.
    private void MarkSettingsDirty()
    {
        if (!_initialized || _changingLanguage || _previewSettling) return;
        SchedulePreferenceSave();
        if (!_model.IsConnected) return;
        _settingsDirty = true;
        UpdateApplyBar();
    }
    private void UpdateApplyBar()
    {
        if (_reconnectStopCancellation is { } stop)
        {
            ApplyBar.Message = L.T(stop.IsCancellationRequested
                ? "已取消重新连接。正在安全完成停止，不会自动启动新的连接。"
                : "正在安全停止旧连接。现在可以取消后续启动，但不会中断停止。");
            ApplyReconnectButton.Content = ReconnectStopAction;
            ApplyReconnectButton.IsEnabled = !stop.IsCancellationRequested;
            ApplyBar.IsOpen = true;
            return;
        }
        ApplyBar.Message = L.T("设置修改后重新连接生效。");
        ApplyReconnectButton.Content = L.T("重新连接并应用");
        ApplyReconnectButton.IsEnabled = true;
        ApplyBar.IsOpen = _settingsDirty && _model.IsConnected && _model.LibraryViewUsable;
    }
    private void Setting_Changed(object sender, RoutedEventArgs e)
    {
        MarkSettingsDirty();
        if (ReferenceEquals(sender, DnsSelector)) RetireDnsRevealIfInputChanged();
        if (ReferenceEquals(sender, TunToggle) || ReferenceEquals(sender, SystemProxyToggle)) UpdateDashboard();
        UpdateSettingDetails();
    }
    private void CustomDnsBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        RetireDnsRevealIfInputChanged();
        MarkSettingsDirty();
    }

    private void Navigate_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not FrameworkElement { Tag: string page }) return;
        NavigateTo(page);
    }
    private void Navigate_Checked(object sender, RoutedEventArgs e)
    {
        MoveNavPill(sender);
        if (sender is RadioButton { Tag: string page }) NavigateTo(page);
    }
    private void NavAccelerator_Invoked(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        var index = sender.Key - global::Windows.System.VirtualKey.Number1;
        if (index is < 0 or >= 6) return;
        args.Handled = true;
        NavigateTo(AcceleratorPages[index]);
    }
    private void EscapeAccelerator_Invoked(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        _dnsValidationReveal = null;
        if (TryCancelReconnectStop()) { args.Handled = true; return; }
        if (_connectCancellation is { } connection) connection.Cancel();
        else if (CancelRetry()) { }
        else if (_operationCancelTicket is { } ticket) RequestOperationCancellation(ticket);
        else if (_diagnosticsCancellation is not null || _nodeProbeCancellation is not null) CancelActiveProbe();
        else if (_page == "1" && _importOpen) SetImportOpen(false);
        else if (_page == "1" && SubscriptionSearchBox.FocusState != FocusState.Unfocused && SubscriptionSearchBox.Text.Length > 0)
            SubscriptionSearchBox.Text = "";
        else if (!string.IsNullOrEmpty(MessageText.Text)) MessageText.Text = "";
        else return;
        args.Handled = true;
    }


    // --- Traffic sampling: pushed by ConnectionSampling from a worker, marshalled to the UI thread, text only. ---

    private bool IsMinimized() => AppWindow.Presenter is Microsoft.UI.Windowing.OverlappedPresenter { State: Microsoft.UI.Windowing.OverlappedPresenterState.Minimized };

    private void UpdateSampling()
    {
        SyncDashboardTelemetry();
        var endpoint = _model.ActiveConnection;
        // Preview uses a synthetic port-zero endpoint; it never starts a sampler.
        var wanted = !_closed && !_hiddenToTray && _model.IsConnected && endpoint is { MixedPort: > 0 } && !IsMinimized();
        if (wanted && (_samplingCancellation is null || !ReferenceEquals(endpoint, _samplingEndpoint)))
        { _idleTrafficSamples = 0; StartSampling(2); }
        else if (!wanted && _samplingCancellation is not null) StopSampling(suspendRates: true);
    }

    private void StartSampling(int seconds)
    {
        StopSampling();
        if (_model.ActiveConnection is not { MixedPort: > 0 } endpoint || !_model.IsConnected) return;
        var cancellation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        _samplingCancellation = cancellation;
        _samplingEndpoint = endpoint;
        _samplingSeconds = seconds;
        var generation = _samplingGeneration;
        var sampling = ConnectionSampling.WithTrafficFrames(
            _ => Task.FromResult(_model.IsConnected && ReferenceEquals(endpoint, _model.ActiveConnection)),
            async token =>
            {
                try { return await _model.ReadTrafficFrameAsync(endpoint, token); }
                catch (Exception error) when (error is HttpRequestException or System.Text.Json.JsonException or IOException or KeyNotFoundException or FormatException or InvalidOperationException)
                { return new(-1L, -1L); }
                catch (OperationCanceledException) when (!token.IsCancellationRequested) { return new(-1L, -1L); } // one slow request, not shutdown
            });
        sampling.Updated += (_, sample) => DispatcherQueue.TryEnqueue(() => ApplySample(sample, generation, endpoint));
        _ = ObserveSamplingAsync(sampling, cancellation, TimeSpan.FromSeconds(seconds), endpoint);
    }

    private void StopSampling(bool suspendRates = false)
    {
        // A suspended sampler has no current-rate observation. Keep the actual
        // cumulative counters and chart history, and never invalidate a rate
        // during the ordinary 2s/10s adaptive sampler replacement.
        if (suspendRates && _samplingEndpoint is { } endpoint)
            _sessionTraffic.SuspendRates(endpoint);
        var cancellation = _samplingCancellation;
        _samplingCancellation = null;
        _samplingEndpoint = null;
        _samplingGeneration++;
        try { cancellation?.Cancel(); }
        catch (ObjectDisposedException) { }
    }

    // Awaiting the run task is how a sampling failure reaches the UI; cancellation is the normal way out.
    private async Task ObserveSamplingAsync(ConnectionSampling sampling, CancellationTokenSource cancellation, TimeSpan interval, ConnectionEndpoint endpoint)
    {
        try { await sampling.RunAsync(cancellation.Token, interval); }
        catch (OperationCanceledException) { }
        catch (Exception error)
        {
            if (!_closed && ReferenceEquals(_samplingCancellation, cancellation) &&
                ReferenceEquals(endpoint, _model.ActiveConnection) && ReferenceEquals(endpoint, _sessionTraffic.Endpoint))
            {
                _traffic.Clear();
                _sessionTraffic.ObserveSample(endpoint, new(false, 0, 0));
                PaintTrafficSample();
                Toast(error.Message, MessageKind.Error);
            }
        }
        finally
        {
            if (ReferenceEquals(_samplingCancellation, cancellation))
            {
                _samplingCancellation = null;
                _samplingEndpoint = null;
            }
            cancellation.Dispose();
        }
    }

    // --- Tray: menu state is read when the menu opens, so it always matches the window. ---

    private TrayState CurrentTrayState()
    {
        var stop = _reconnectStopCancellation;
        var connect = _connectCancellation ?? _retryWait;
        var cancellable = connect is not null || stop is not null;
        var revision = _model.NetworkRevision;
        var endpoint = _model.ActiveConnection;
        var connected = _model.IsConnected;
        var coherent = revision == _model.NetworkRevision && ReferenceEquals(endpoint, _model.ActiveConnection) &&
            (!connected || endpoint is not null);
        bool usable = !_closed && !_shuttingDown && _dataLoaded && _model.LibraryViewUsable && coherent && !cancellable && !_busy;
        var draft = usable && connected && _settingsDirty ? new TrayDraft(ReadPreferenceControls(),
            SubscriptionComboBox.SelectedItem as SubscriptionRecord, NodeComboBox.SelectedItem as ProxyNode,
            _model.AppRoutes.ToArray(), _model.Services.ToArray()) : null;
        return new(connected, connect is not null,
            _closed || _shuttingDown || !_dataLoaded || stop?.IsCancellationRequested == true ||
            (!cancellable && (!coherent || (_busy || (!_model.LibraryViewUsable && !connected)))),
            stop, stop?.IsCancellationRequested == true, connect, endpoint, revision, usable, draft);
    }

    private bool CanPresentTrayWindow => !_closed && !_shuttingDown && !_shutdownComplete;

    private void ShowFromTray() => TryShowFromTray();

    private bool TryShowFromTray()
    {
        // A native callback can already be queued when shutdown retires the
        // tray and window. Do not resurrect either the UI or its sampler.
        if (!CanPresentTrayWindow) return false;
        try
        {
            AppWindow.Show();
            if (!CanPresentTrayWindow) return false;
            _hiddenToTray = false;
            // A visible window can still be minimized. Preserve maximized and
            // every other presenter state, and activate explicitly as before.
            if (AppWindow.Presenter is Microsoft.UI.Windowing.OverlappedPresenter
                { State: Microsoft.UI.Windowing.OverlappedPresenterState.Minimized } presenter)
            {
                if (!CanPresentTrayWindow) return false;
                presenter.Restore(false);
            }
            if (!CanPresentTrayWindow) return false;
            Activate();
            if (!CanPresentTrayWindow) return false;
            var minimized = IsMinimized();
            if (!CanPresentTrayWindow) return false;
            _minimized = minimized; // Use the actual presenter state; Changed still owns a later transition.
            UpdateSampling();
            return CanPresentTrayWindow;
        }
        catch (Exception error) when (!CanPresentTrayWindow &&
            (error is InvalidOperationException or System.Runtime.InteropServices.COMException))
        { return false; } // An already retired native window may reject a previously queued presentation.
    }

    private void TrayQuickExit(TrayState expected)
    {
        var current = CurrentTrayState();
        if (!expected.QuickExitAvailable || !current.QuickExitAvailable || !expected.SameStableAction(current) ||
            !TryShowFromTray()) return;
        NavigateTo("0");
        RootGrid.UpdateLayout();
        ExitButton_Click(ExitButton, new RoutedEventArgs());
    }

    private async void TrayApplyDraft(TrayState expected)
    {
        if (_closed || _shuttingDown || !expected.SameApplyAction(CurrentTrayState())) return;
        // Uses the same validated/cancellable ordinary reconnect, including
        // durable preference save before the existing session is stopped.
        await ConnectTransitionAsync(reconnect: true);
    }

    private async void TrayToggleConnection(TrayState expected)
    {
        // The native menu may outlive the stop phase; a queued old Cancel
        // must never become a fresh Connect or target a different stop owner.
        if (_closed || _shuttingDown || expected.Busy) return;
        if (expected.ReconnectStopOwner is { } owner)
        {
            // IsConnected may already be false while the same stop still
            // owns cleanup. The exact cancellation intent remains valid.
            if (ReferenceEquals(owner, _reconnectStopCancellation)) TryCancelReconnectStop();
            return;
        }
        if (expected.ConnectOwner is { } connect)
        {
            // This intent was Cancel, never Connect or Disconnect. The exact
            // in-flight start may publish its endpoint before it drains.
            if (ReferenceEquals(connect, _retryWait)) CancelRetry();
            else if (_reconnectStopCancellation is null && ReferenceEquals(connect, _connectCancellation)) connect.Cancel();
            return;
        }
        if (_reconnectStopCancellation is not null || _connectCancellation is not null || RetryPending ||
            !expected.SameStableAction(CurrentTrayState())) return;
        // Execute the action displayed by this menu, not another toggle read
        // that could turn an old Disconnect into Connect after core exit.
        if (expected.Connected)
        {
            await DisconnectFromUserAsync();
            return;
        }
        // Without a usable selection the connect attempt could only fail with a message nobody would see: show the window instead.
        if (!HasExitSelection)
        {
            ShowFromTray();
            return;
        }
        await ConnectTransitionAsync(reconnect: false);
    }

    private async void RefreshSubscription_Click(object sender, RoutedEventArgs e)
    {
        var selected = SubscriptionListView.SelectedItems.Cast<SubscriptionRecord>().ToArray();
        if (selected.Length == 0) { MessageText.Text = L.T("请先勾选需要更新的订阅"); return; }
        await RefreshSubscriptionsAsync(selected);
    }

    private async void RefreshRemoteSubscriptions_Click(object sender, RoutedEventArgs e)
    {
        var remote = _model.Subscriptions.Where(ProfileRefresh.CanRefresh).ToArray();
        if (remote.Length != 0) await RefreshSubscriptionsAsync(remote);
    }

    private async Task RefreshSubscriptionsAsync(SubscriptionRecord[] selected, ProfileFailedRetry? retryOffer = null)
    {
        await RunCancellableAsync(async token =>
        {
            if (retryOffer is not null)
            {
                // RunCancellableAsync has synchronously acquired _busy for
                // this action; false here means no *other* running action.
                selected = _failedRetries.Resolve(retryOffer, _model.Subscriptions.ToArray(),
                    !_closed && _dataLoaded && _model.LibraryViewUsable, running: false);
                if (selected.Length == 0) { MessageText.Text = L.T("没有仍可重试的失败订阅。"); return; }
            }
            _failedRetries.BeginOperation();
            int updated = 0, unchanged = 0, failed = 0, skipped = 0;
            try
            {
                foreach (var record in selected)
                {
                    token.ThrowIfCancellationRequested();
                    // A superseded instance never fetches by a reused provider ID.
                    if (!_model.IsCurrentProfileReference(record)) { skipped++; continue; }

                    // The added preflight applies only to explicit failed-only
                    // retry. Read-only, per exact item, after preceding awaits.
                    if (retryOffer is not null && !await _model.VerifyRetryProfileAsync(record, token))
                    { skipped++; continue; }
                    token.ThrowIfCancellationRequested();
                    if (!_model.IsCurrentProfileReference(record)) { skipped++; continue; }
                    _failedRetries.Retire(record);

                    // Retire the prior terminal label before this attempt. If
                    // cancellation/commit failure prevents an acknowledgement, it
                    // must not become a new remote failure or keep an old result.
                    RetireRefreshPresentation(record);
                    token.ThrowIfCancellationRequested();
                    var receipt = await UpdateSubscriptionWithReviewAsync(
                        record, record.Name, record.Source, token, refreshOnly: true);
                    var (outcome, subject) = receipt;
                    // Remember a model-acknowledged save BEFORE checking caller
                    // cancellation. Do not invent an outcome for an unknown attempt.
                    if (outcome == ProfileRefreshResult.Updated) updated++;
                    token.ThrowIfCancellationRequested();
                    ReportRefreshPresentation(subject, outcome, receipt.HttpFailure);
                    _failedRetries.RecordReported(record, subject, outcome);
                    switch (outcome)
                    {
                        case ProfileRefreshResult.Updated: break;
                        case ProfileRefreshResult.Unchanged: unchanged++; break;
                        case ProfileRefreshResult.Declined or ProfileRefreshResult.LocalFile: skipped++; break;
                        default: failed++; break;
                    }
                }
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested)
            {
                Toast(L.F($"订阅刷新已取消。已确认保存 {updated} 份；未获得结果的刷新未记为失败。"), MessageKind.Warning);
                return;
            }
            catch (ProfileRetrySourceUnverified)
            {
                _failedRetries.BlockUntilReopen();
                throw;
            }
            catch (ProfileEditPhaseFailure error) when (error.Phase == ProfileEditPhase.Persistence)
            {
                _failedRetries.BlockUntilReopen();
                throw;
            }
            Toast(L.F($"已更新 {updated} · 无变化 {unchanged} · 跳过 {skipped} · 失败 {failed}"), failed > 0 ? MessageKind.Warning : MessageKind.Info);
        });
    }

    private async void EditSubscription_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || _shuttingDown || !_dataLoaded || _page != "1" ||
            _subscriptionEditDialogOpen || _subscriptionRenameOpen || RejectUnavailableLibrary() || RootGrid.XamlRoot is null) return;
        if (SubscriptionListView.SelectedItems.Count != 1 ||
            SubscriptionListView.SelectedItems[0] is not SubscriptionRecord record)
        { MessageText.Text = L.T("编辑时请只选择一份订阅"); return; }
        if (!_model.IsCurrentProfileReference(record))
        { MessageText.Text = L.T("订阅在预览期间已变化，请重新读取"); return; }
        var originalName = record.Name;
        var editableRemote = ProfileRefresh.CanRefresh(record);
        var name = new TextBox { Header = L.T("名称"), Text = originalName };
        var url = new TextBox { Header = L.T("订阅链接（保存后重新获取）"), Text = record.Source,
            IsEnabled = editableRemote };
        var validation = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(validation, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
        var panel = new StackPanel { Spacing = 16 };
        var options = record.Options ?? new();
        var words = new TextBox { Header = L.T("隐藏名称包含这些词的节点"), PlaceholderText = L.T("例如：剩余, 到期, 官网"), Text = options.HiddenWords };
        var multiplier = new NumberBox { Header = L.T("隐藏倍率高于此值的节点"), PlaceholderText = L.T("不限"), Value = options.MaxMultiplier ?? double.NaN, Minimum = 0 };
        var hourChoices = new int?[] { null }.Concat(SubscriptionCheckOptions.Choices.Where(hours => hours > 0).Select(hours => (int?)hours)).ToArray();
        var hours = new ComboBox { Header = L.T("自动检查间隔"), HorizontalAlignment = HorizontalAlignment.Stretch,
            ItemsSource = hourChoices.Select(value => value is { } own ? L.F($"每 {own} 小时") : L.T("跟随通用设置")).ToArray(),
            SelectedIndex = Math.Max(0, Array.IndexOf(hourChoices, options.CheckHours)) };
        var agent = new TextBox { Header = "User-Agent", PlaceholderText = SubscriptionImporter.DefaultUserAgent, Text = options.UserAgent };
        var more = new StackPanel { Spacing = 12 };
        foreach (var field in new FrameworkElement[] { words, multiplier, hours, agent }) more.Children.Add(field);
        panel.Children.Add(name); panel.Children.Add(url);
        if (editableRemote) panel.Children.Add(new Expander { Header = L.T("更多"), Content = more, IsExpanded = record.Options is { } set && set != new SubscriptionOptions(),
            HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch });
        panel.Children.Add(validation);
        var dialog = new ContentDialog { Title = L.T("编辑订阅"), Content = new ScrollViewer { Content = panel, MaxHeight = 480 }, PrimaryButtonText = L.T("保存"),
            CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
            DefaultButton = ContentDialogButton.Primary };
        string? acceptedSource = null, acceptedName = null;
        SubscriptionOptions? acceptedOptions = null;
        dialog.PrimaryButtonClick += (dialogSender, args) =>
        {
            acceptedSource = acceptedName = null;
            if (_closed || _shuttingDown || _busy || !_model.LibraryViewUsable ||
                !_model.IsCurrentProfileReference(record) || record.Name != originalName)
            {
                args.Cancel = true;
                validation.Text = L.T("订阅在预览期间已变化，请重新读取");
                validation.Visibility = Visibility.Visible;
                return;
            }
            try
            {
                if (!editableRemote && !string.Equals(url.Text, record.Source, StringComparison.Ordinal))
                    throw new InvalidDataException(L.T("本地订阅的来源不可在此修改。"));
                // Validate before the existing refresh/review lifecycle can
                // retire evidence or report an invalid source as unchanged.
                if (!SubscriptionOptions.ValidUserAgent(agent.Text.Trim())) throw new InvalidDataException(L.T("User-Agent 只能包含英文、数字和符号。"));
                acceptedOptions = new SubscriptionOptions
                {
                    UserAgent = agent.Text.Trim(), CheckHours = hourChoices[Math.Max(0, hours.SelectedIndex)],
                    HiddenWords = SubscriptionOptions.NormalizeWords(words.Text) ?? throw new InvalidDataException(L.T("隐藏词最多 24 个，每个不超过 48 字。")),
                    MaxMultiplier = double.IsFinite(multiplier.Value) && multiplier.Value > 0 ? multiplier.Value : null,
                };
                acceptedSource = SubscriptionImporter.ResolveEditedRemoteSource(record, url.Text) ?? record.Source;
                acceptedName = name.Text;
            }
            catch (InvalidDataException error)
            {
                args.Cancel = true;
                validation.Text = error.Message;
                validation.Visibility = Visibility.Visible;
                if (editableRemote) url.Focus(FocusState.Programmatic);
            }
        };

        ContentDialogResult dialogResult;
        _subscriptionEditDialogOpen = true;
        try { dialogResult = await dialog.ShowAsync(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            if (!_closed && !_shuttingDown)
                Toast(L.T("无法打开订阅编辑，请先关闭当前面板。"), MessageKind.Warning);
            return;
        }
        finally { _subscriptionEditDialogOpen = false; }
        if (dialogResult != ContentDialogResult.Primary || acceptedSource is null || acceptedName is null ||
            _closed || _shuttingDown || _busy || _page != "1") return;
        var confirmedSource = acceptedSource;
        var confirmedName = acceptedName;

        await RunCancellableAsync(async token =>
        {
            bool acknowledgedSave = false;
            try
            {
                if (!_model.IsCurrentProfileReference(record) || record.Name != originalName)
                    throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
                if (!editableRemote && !string.Equals(confirmedSource, record.Source, StringComparison.Ordinal))
                    throw new InvalidDataException(L.T("本地订阅的来源不可在此修改。"));
                _ = SubscriptionImporter.ResolveEditedRemoteSource(record, confirmedSource);
                token.ThrowIfCancellationRequested();
                // An edit may contain an unsaved new URL. Retire the old
                // failure but never make an edit failure a refresh offer.
                _failedRetries.BeginOperation();
                _failedRetries.Retire(record);
                RetireRefreshPresentation(record);
                var (result, subject) = await UpdateSubscriptionWithReviewAsync(record, confirmedName, confirmedSource, token, options: acceptedOptions);
                acknowledgedSave = result == ProfileRefreshResult.Updated;
                token.ThrowIfCancellationRequested();
                ReportRefreshPresentation(subject, result);
                if (result != ProfileRefreshResult.Declined) MessageText.Text = L.T(acknowledgedSave ? "订阅已保存" : "已是最新");
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested)
            {
                Toast(L.T(acknowledgedSave
                    ? "操作已取消，本次已确认保存的订阅仍然保留。"
                    : "订阅编辑已取消。已保存的修改不会回滚；未确认的结果不记为失败。"), MessageKind.Warning);
            }
            catch (ProfileEditPhaseFailure error) when (error.Phase == ProfileEditPhase.Persistence)
            {
                _failedRetries.BlockUntilReopen();
                throw;
            }
        });
    }

    private async void RunDiagnostics_Click(object sender, RoutedEventArgs e)
    {
        if (_nodeProbeCancellation is not null || _diagnosticsCancellation is not null) return;
        if (DiagnosticConsent.IsChecked != true) { MessageText.Text = L.T("请先允许本次检测访问测试网站"); return; }
        if (!_model.IsConnected || _model.ActiveConnection is not { } bundle) { MessageText.Text = L.T("请先连接代理"); return; }
        await RunActionAsync(async () =>
        {
            using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
            cancellation.CancelAfter(TimeSpan.FromSeconds(45));
            _diagnosticsCancellation = cancellation;
            UpdateProbeControls();
            var revision = _model.NetworkRevision;
            _diagnosticEvidenceIdentity = new DiagnosticEvidenceIdentity(bundle, revision);
            var rows = new DiagnosticResultList();
            DiagnosticResults.ItemsSource = rows;
            _diagnosticsHistorical = false;
            _diagnosticRunState = DiagnosticRunState.Running;
            _diagnosticsMeasuredAt = null;
            DiagnosticEvidenceText.Text = "";
            var acceptingProgress = true;
            var progress = new Progress<ProbeResult>(result =>
            {
                if (!acceptingProgress || cancellation.IsCancellationRequested || !EvidenceStillCurrent(bundle, revision)) return;
                rows.Record(result);
                DiagnosticProgress.Text = $"{rows.CompletedCount} / {rows.Count}";
            });
            DiagnosticProgress.Text = $"0 / {NetworkDiagnostics.Targets.Count + 2}";
            try
            {
                var results = await NetworkDiagnostics.RunAsync(bundle, cancellation.Token, progress);
                cancellation.Token.ThrowIfCancellationRequested();
                if (!EvidenceStillCurrent(bundle, revision)) return;
                foreach (var result in results) rows.Record(result);
                _diagnosticRunState = DiagnosticRunState.Completed;
                _diagnosticsMeasuredAt = DateTimeOffset.Now;
                DiagnosticProgress.Text = NetworkDiagnostics.CompletionText(results);
            }
            catch (OperationCanceledException)
            {
                DiagnosticProgress.Text = L.T("检测已停止，未完成项不作结论");
                MessageText.Text = L.T("检测已停止，未完成项不作结论");
            }
            finally
            {
                acceptingProgress = false;
                if (_diagnosticRunState == DiagnosticRunState.Running) _diagnosticRunState = DiagnosticRunState.Incomplete;
                if (!_closed && !EvidenceStillCurrent(bundle, revision)) _diagnosticsHistorical = true;
                _diagnosticsCancellation = null;
                DiagnosticConsent.IsChecked = false;
                UpdateProbeControls();
            }
        });
    }
    private bool EvidenceStillCurrent(ConnectionEndpoint bundle, long revision) => !_closed && _model.IsConnected &&
        ReferenceEquals(bundle, _model.ActiveConnection) && revision == _model.NetworkRevision;
    private void UpdateProbeControls()
    {
        // A page's Stop belongs to its own operation; Escape and network changes
        // deliberately cancel whichever operation is active.
        var idle = _diagnosticsCancellation is null && _nodeProbeCancellation is null;
        RunDiagnosticsButton.IsEnabled = idle;
        TestNodesButton.IsEnabled = idle;
        QuickTestButton.IsEnabled = idle && _model.LibraryViewUsable;
        UpdateFilteredProbeButton();
        StopDiagnosticsButton.IsEnabled = _diagnosticsCancellation is { IsCancellationRequested: false };
        StopNodeTestButton.IsEnabled = _nodeProbeCancellation is { IsCancellationRequested: false };
        UpdateEvidence(); // a run that ended or stopped no longer animates
        // Stop takes the place of Start instead of standing beside it.
        StopDiagnosticsButton.Visibility = _diagnosticsCancellation is null ? Visibility.Collapsed : Visibility.Visible;
        RunDiagnosticsButton.Visibility = _diagnosticsCancellation is null ? Visibility.Visible : Visibility.Collapsed;
        StopNodeTestButton.Visibility = _nodeProbeCancellation is null ? Visibility.Collapsed : Visibility.Visible;
    }

    private void CancelProbe(CancellationTokenSource? running)
    {
        running?.Cancel();
        UpdateProbeControls();
    }

    private void CancelActiveProbe() => CancelProbe(_diagnosticsCancellation ?? _nodeProbeCancellation);
    private void StopDiagnostics_Click(object sender, RoutedEventArgs e) => CancelProbe(_diagnosticsCancellation);
    private void StopNodeTest_Click(object sender, RoutedEventArgs e) => CancelProbe(_nodeProbeCancellation);

    private static string[] StrategyNames() => [L.T("最低延迟"), L.T("故障切换"), L.T("负载均衡")];
    private string PreferencesPath => Path.Combine(Path.GetDirectoryName(_themePath)!, "preferences.bin");
    private Preferences ReadPreferenceControls(string? explicitDomainDraft = null)
    {
        var chain = _unresolvedChain.ForStorage((ChainSubscription.SelectedItem as SubscriptionRecord)?.Id,
            (ChainNode.SelectedItem as ProxyNode)?.Id);
        return new Preferences(_namedDefaultId is { } group ? NamedExitGroupGraph.SelectionId(group) : (SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Id ?? _missingSubscriptionId,
            _namedDefaultId is null ? (NodeComboBox.SelectedItem as ProxyNode)?.Id ?? _missingFixedNodeId : null, RoutingSelector.SelectedIndex, DnsSelector.SelectedIndex,
            Ipv6Toggle.IsOn, StunToggle.IsOn, CustomDnsBox.Text.Trim(), TunToggle.IsOn, ChinaDirectToggle.IsOn, ChainToggle.IsOn,
            chain.Subscription, chain.Node, explicitDomainDraft ?? _domainDraft.Committed, _nameRules, Math.Max(0, StrategySelector.SelectedIndex), SystemProxyToggle.IsOn, _bootstrapProfile, _bootstrapEndpoint, _defaultNodeGroups);
    }

    private sealed record DnsValidationReveal(PageVisitMemory.Visit? Visit, int Index, string Draft, string Message)
    {
        internal bool FocusAttempted { get; set; }
        internal bool FocusAcquired { get; set; }
    }
    private DnsValidationReveal? _dnsValidationReveal;

    private void RetireDnsRevealIfInputChanged()
    {
        if (_dnsValidationReveal is { } reveal &&
            (DnsSelector.SelectedIndex != reveal.Index || !string.Equals(CustomDnsBox.Text, reveal.Draft, StringComparison.Ordinal)))
            _dnsValidationReveal = null;
    }

    private void DnsValidationEditorGotFocus()
    {
        if (_dnsValidationReveal is { FocusAttempted: true } reveal && OwnsDnsValidationReveal(reveal) &&
            CustomDnsBox.FocusState != FocusState.Unfocused) reveal.FocusAcquired = true;
    }

    private void DnsValidationEditorLostFocus()
    {
        // A same-page reconnect click may deliver the old editor's loss of
        // focus after queuing its replacement correction. Only retire a
        // correction that actually acquired focus and has now lost it.
        if (_dnsValidationReveal is { FocusAcquired: true } && CustomDnsBox.FocusState == FocusState.Unfocused)
            _dnsValidationReveal = null;
    }

    private bool OwnsDnsValidationReveal(DnsValidationReveal reveal) =>
        ReferenceEquals(_dnsValidationReveal, reveal) && !_closed && !_shuttingDown && !_hiddenToTray && !_minimized &&
        _page == "3" && _pageVisits.IsCurrent(reveal.Visit) && DnsSelector.SelectedIndex == reveal.Index &&
        string.Equals(CustomDnsBox.Text, reveal.Draft, StringComparison.Ordinal) &&
        !DnsPreferenceDraft.CanConnect(reveal.Index, reveal.Draft) &&
        MessageBar.Visibility == Visibility.Visible && MessageBar.Opacity > 0 && MessageBar.IsHitTestVisible &&
        string.Equals(MessageText.Text, reveal.Message, StringComparison.Ordinal);

    private bool ValidateDnsBeforeConnection()
    {
        _dnsValidationReveal = null;
        if (DnsPreferenceDraft.CanConnect(DnsSelector.SelectedIndex, CustomDnsBox.Text)) return true;
        if (_hiddenToTray) ShowFromTray();
        NavigateTo("3");
        var message = L.T("自订 DNS 必须是有效的 HTTPS 或 TLS 地址");
        Toast(message);
        var reveal = new DnsValidationReveal(_pageVisits.Current, DnsSelector.SelectedIndex, CustomDnsBox.Text, message);
        _dnsValidationReveal = reveal;
        DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            if (!OwnsDnsValidationReveal(reveal)) return;
            // The normal page restoration was already queued. Flush the live
            // Settings layout before measuring, not a cached page or assumed height.
            RootGrid.UpdateLayout();
            if (!OwnsDnsValidationReveal(reveal)) return;
            // Do not compete with an automatic focus-to-bottom request.
            // Other focus changes keep the normal ScrollViewer behavior.
            var autoBring = ContentScroll.BringIntoViewOnFocusChange;
            bool focusAccepted;
            try
            {
                ContentScroll.BringIntoViewOnFocusChange = false;
                reveal.FocusAttempted = true;
                focusAccepted = CustomDnsBox.Focus(FocusState.Programmatic);
                if (focusAccepted && OwnsDnsValidationReveal(reveal) && CustomDnsBox.FocusState != FocusState.Unfocused)
                    reveal.FocusAcquired = true;
            }
            finally { ContentScroll.BringIntoViewOnFocusChange = autoBring; }
            if (!OwnsDnsValidationReveal(reveal)) return;
            RootGrid.UpdateLayout();
            if (!OwnsDnsValidationReveal(reveal)) return;
            if (TryMeasureDnsReveal(out var target, out _, out _))
            {
                ContentScroll.ChangeView(null, target, null, !PageMotion.AnimationsAllowed);
            }
            else
            {
                // A transient or extremely small layout may not admit a full
                // measured reveal; still offer the normal focus affordance.
                CustomDnsBox.StartBringIntoView(new BringIntoViewOptions
                {
                    VerticalAlignmentRatio = 0.35,
                    AnimationDesired = PageMotion.AnimationsAllowed,
                });
            }
            // A refused focus request gets the same visible correction but
            // no continuing ownership of future caret/scroll requests.
            if (!focusAccepted && ReferenceEquals(_dnsValidationReveal, reveal)) _dnsValidationReveal = null;
        });
        return false;
    }

    // A framework focus/caret request may be routed after Focus() returns.
    // While this exact validation visit owns the notice, let the normal
    // scrolling parent reveal the editor *and* the space behind the notice.
    private void CustomDnsBox_BringIntoViewRequested(UIElement sender, BringIntoViewRequestedEventArgs args)
    {
        if (_dnsValidationReveal is not { } reveal || !OwnsDnsValidationReveal(reveal) ||
            !IsEditorDescendant(CustomDnsBox, args.OriginalSource as DependencyObject) ||
            !IsEditorDescendant(CustomDnsBox, args.TargetElement) ||
            !TryMeasureDnsReveal(out _, out var above, out var below)) return;
        args.TargetElement = CustomDnsBox;
        args.TargetRect = new global::Windows.Foundation.Rect(0, -above,
            CustomDnsBox.ActualWidth, CustomDnsBox.ActualHeight + above + below);
        args.AnimationDesired = PageMotion.AnimationsAllowed;
    }

    private static bool IsEditorDescendant(FrameworkElement editorBox, DependencyObject? child)
    {
        for (var i = 0; child is not null && i < 64; i++)
        {
            if (ReferenceEquals(child, editorBox)) return true;
            child = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetParent(child);
        }
        return false;
    }

    private bool TryMeasureDnsReveal(out double target, out double above, out double below) =>
        TryMeasureEditorReveal(CustomDnsBox, true, out target, out above, out below);

    private bool TryMeasureEditorReveal(FrameworkElement editorBox, bool reserveNotice, out double target, out double above, out double below)
    {
        target = above = below = 0;
        var xamlRoot = RootGrid.XamlRoot;
        if (xamlRoot is null || !ReferenceEquals(editorBox.XamlRoot, xamlRoot) ||
            !double.IsFinite(ContentScroll.ZoomFactor) || Math.Abs(ContentScroll.ZoomFactor - 1) > 0.001) return false;
        ScrollContentPresenter? presenter = null;
        var current = (DependencyObject)editorBox;
        for (var depth = 0; depth < 64 && !ReferenceEquals(current, ContentScroll); depth++)
        {
            var parent = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetParent(current);
            if (parent is null) return false;
            current = parent;
            if (current is not ScrollContentPresenter view) continue;
            if (presenter is not null) return false;
            presenter = view;
        }
        if (presenter is null || !ReferenceEquals(current, ContentScroll)) return false;
        global::Windows.Foundation.Rect Bounds(FrameworkElement element, double width, double height) =>
            element.TransformToVisual(null).TransformBounds(new global::Windows.Foundation.Rect(0, 0, width, height));
        var root = Bounds(RootGrid, RootGrid.ActualWidth, RootGrid.ActualHeight);
        var viewport = Bounds(presenter, presenter.ViewportWidth, presenter.ViewportHeight);
        var editor = Bounds(editorBox, editorBox.ActualWidth, editorBox.ActualHeight);
        var toast = reserveNotice ? Bounds(MessageBar, MessageBar.ActualWidth, MessageBar.ActualHeight) :
            new global::Windows.Foundation.Rect(viewport.X, viewport.Y + viewport.Height, viewport.Width, viewport.Height);
        return TryDnsRevealOffset(root, viewport, editor, toast, xamlRoot.RasterizationScale,
            ContentScroll.VerticalOffset, ContentScroll.ScrollableHeight, out target, out above, out below);
    }

    private static bool TryDnsRevealOffset(global::Windows.Foundation.Rect root, global::Windows.Foundation.Rect viewport,
        global::Windows.Foundation.Rect editor, global::Windows.Foundation.Rect toast, double scale,
        double offset, double extent, out double target, out double above, out double below)
    {
        target = above = below = 0;
        static double Right(global::Windows.Foundation.Rect r) => r.X + r.Width;
        static double Bottom(global::Windows.Foundation.Rect r) => r.Y + r.Height;
        static bool Valid(global::Windows.Foundation.Rect r) =>
            double.IsFinite(r.X) && double.IsFinite(r.Y) && double.IsFinite(r.Width) && double.IsFinite(r.Height) &&
            double.IsFinite(Right(r)) && double.IsFinite(Bottom(r)) && r.Width > 0 && r.Height > 0;
        if (!Valid(root) || !Valid(viewport) || !Valid(editor) || !Valid(toast) ||
            !double.IsFinite(scale) || scale <= 0 || !double.IsFinite(offset) || !double.IsFinite(extent) ||
            offset < 0 || offset > extent) return false;
        var min = 2 / scale;
        var left = Math.Max(root.X, viewport.X);
        var right = Math.Min(Right(root), Right(viewport));
        if (editor.X < left + min || Right(editor) > right - min) return false;
        var clipTop = Math.Max(root.Y, viewport.Y);
        var clipBottom = Math.Min(Math.Min(Bottom(root), Bottom(viewport)), toast.Y);
        // Prefer comfortable breathing room; if it is physically unattainable
        // at an endpoint, still require the complete field and a 2px clearance.
        foreach (var gap in new[] { Math.Max(12, min), min })
        {
            var top = clipTop + gap;
            var bottom = clipBottom - gap;
            var low = Math.Max(0, offset + Bottom(editor) - bottom);
            var high = Math.Min(extent, offset + editor.Y - top);
            if (!double.IsFinite(low) || !double.IsFinite(high) || low > high) continue;
            // Preserve a position that already fits. Otherwise choose an actual
            // legal offset with the field in the upper-middle unobscured region.
            var preferred = offset >= low && offset <= high ? offset :
                offset + editor.Y - (top + 0.35 * (bottom - top - editor.Height));
            target = Math.Clamp(preferred, low, high);
            above = top - viewport.Y;
            below = Bottom(viewport) - bottom;
            return double.IsFinite(target) && double.IsFinite(above) && double.IsFinite(below);
        }
        return false;
    }

    // A crash, a kill or a power cut must not lose choices made since the last connection.
    private void SchedulePreferenceSave()
    {
        if (!_dataLoaded || _closed || _shuttingDown || PreviewFixtures.Demo) return;
        if (_preferenceSaveTimer is null)
        {
            _preferenceSaveTimer = DispatcherQueue.CreateTimer();
            _preferenceSaveTimer.Interval = TimeSpan.FromSeconds(1);
            _preferenceSaveTimer.IsRepeating = false;
            _preferenceSaveTimer.Tick += (_, _) => { if (!_closed && !_shuttingDown) TrySavePreferences(); };
        }
        _preferenceSaveTimer.Stop();
        _preferenceSaveTimer.Start();
    }

    private void EndWindowsSession()
    {
        if (_closed) return;
        _model.RestoreSystemProxy();
        if (!_shuttingDown) TrySavePreferences();
    }

    private bool TrySavePreferences(string? explicitDomainDraft = null)
    {
        // Until the library has been read the selectors are empty; saving now would overwrite the stored choices.
        if (!_dataLoaded || !_model.LibraryViewUsable) return false;
        try
        {
            var value = ReadPreferenceControls(explicitDomainDraft);
            // An invalid active custom draft may remain in the textbox, but
            // automatic close or unrelated explicit rule saves must not persist
            // that new setting. Keep the previous DNS selection/value while
            // saving any independent valid changes.
            var dns = DnsPreferenceDraft.ForStorage(value.Dns, CustomDnsBox.Text, _savedDnsPreference);
            value = value with { Dns = dns.Profile, CustomDns = dns.Endpoint };
            var comparison = value with { CustomDns = value.CustomDns.Trim() };
            // Merely opening/closing the app is not an edit. In particular, don't
            // replace a newer file with a snapshot when nothing in this UI changed.
            // An explicit Save must still report a real filesystem failure.
            if (explicitDomainDraft is null && comparison == _lastPreferenceView) return true;
            Directory.CreateDirectory(Path.GetDirectoryName(PreferencesPath)!);
            var data = System.Text.Json.JsonSerializer.SerializeToUtf8Bytes(value);
            try { AtomicFile.WriteAllBytes(PreferencesPath, new WindowsDpapiProtector().Protect(data)); }
            finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(data); }
            _lastPreferenceView = comparison;
            _savedDnsPreference = dns;
            return true;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception)
        {
            MessageText.Text = L.T("偏好暂未保存");
            return false;
        }
    }
    private bool TryLoadPreferences()
    {
        try
        {
            var value = _model.InitialPreferences;
            if (value is null) return true; // All three stores were read; preferences genuinely absent.
            _namedDefaultId=NamedExitGroupGraph.SelectedGroup(value.SubscriptionId);
            var record = _model.Subscriptions.FirstOrDefault(item => item.Id == value.SubscriptionId);
            if (_namedDefaultId is not null) { SubscriptionComboBox.SelectedIndex=-1;_missingSubscriptionId=null; }
            else if (record is not null) { SubscriptionComboBox.SelectedItem = record; NodeComboBox.SelectedItem = record.Nodes.FirstOrDefault(node => node.Id == value.NodeId); }
            else if (value.SubscriptionId is not null) { SubscriptionComboBox.SelectedIndex = -1; _missingSubscriptionId = value.SubscriptionId; }
            _missingFixedNodeId = value.NodeId is not null && NodeComboBox.SelectedItem is null ? value.NodeId : null;
            NodeComboBox.PlaceholderText = L.T(_missingFixedNodeId is null ? "自动选择 · 最低延迟" : "原固定节点已移除，请重新选择；不会自动切换出口");
            SyncQuickSelection();
            RoutingSelector.SelectedIndex = Math.Clamp(value.Mode, 0, 2);
            DnsSelector.SelectedIndex = Math.Clamp(value.Dns, 0, 3);
            StrategySelector.SelectedIndex = Math.Clamp(value.Strategy, 0, 2);
            _bootstrapProfile = value.Bootstrap; _bootstrapEndpoint = value.BootstrapEndpoint ?? "";
            _defaultNodeGroups = value.DefaultNodeGroups ?? "";
            Ipv6Toggle.IsOn = value.Ipv6; StunToggle.IsOn = value.Stun; CustomDnsBox.Text = value.CustomDns;
            TunToggle.IsOn = value.Tun; SystemProxyToggle.IsOn = value.UseSystemProxy; ChinaDirectToggle.IsOn = value.ChinaDirect; ChainToggle.IsOn = value.Chain;
            ChainSubscription.SelectedItem = _model.Subscriptions.FirstOrDefault(item => item.Id == value.ChainSubscriptionId);
            ChainNode.SelectedItem = (ChainSubscription.SelectedItem as SubscriptionRecord)?.Nodes.FirstOrDefault(node => node.Id == value.ChainNodeId);
            _unresolvedChain.Restore(value.ChainSubscriptionId, value.ChainNodeId,
                (ChainSubscription.SelectedItem as SubscriptionRecord)?.Id, (ChainNode.SelectedItem as ProxyNode)?.Id);
            RefreshChainPlaceholders();
            _nameRules = value.NameRules ?? "";
            UpdateNameRulesDetail();
            _domainDraft.Restore(value.DomainRules);
            DomainRulesBox.Text = _domainDraft.Committed;
            return true;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.Text.Json.JsonException or System.ComponentModel.Win32Exception) { return false; }
    }

    private async void MainWindow_Closed(object sender, WindowEventArgs args)
        => await ShutdownAsync(closeWindow: false);

    private async Task ShutdownAsync(bool closeWindow)
    {
        if (_shuttingDown || _shutdownComplete) return;
        _shuttingDown = true;
        RetireAppearance();
        RetireUpdateInstaller();
        var appearanceSave = _appearanceWriter?.CloseAndDrainAsync() ?? Task.CompletedTask;
        AbandonPageRestore();
        Strand.Settle();
        _preferenceSaveTimer?.Stop();
        ClearTimedDisconnect();
        TrySavePreferences();
        RetireQualityReport();
        RetireProbeRefresh();
        RetireScheduledSubscriptionChecks();
        RetireNodeContextMenu();
        RetireNodeOrderMenu();
        RetireProxySnapshotForShutdown();
        _closed = true;
        _model.StatusChanged -= ModelStatusChanged;
        _statusRefresh.Close();
        _networkEventDispatch.Close();
        RetirePrivacyForShutdown();
        _routeLabels?.Dispose();
        _libraryQuotaObserver?.Dispose();
        StopUptimeTimer();
        System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged -= NetworkAddressChanged;
        _networkCancellation?.Cancel();
        _tray?.Dispose();
        _minSize?.Dispose();
        _lifetime.Cancel();
        StopSampling();
        try { await Task.WhenAll(StopShareAsync(), _model.DisposeAsync().AsTask(), _subscriptionExport ?? Task.CompletedTask, _scheduledSubscriptionWork ?? Task.CompletedTask, _undoCommit ?? Task.CompletedTask, _diagnosticSaveTask ?? Task.CompletedTask, _proxySnapshotProbe ?? Task.CompletedTask, _cameraScan.Drain, appearanceSave); }
        catch (Exception) { /* On core cleanup failure the encrypted recovery record remains; canceled exports are also awaited. */ }
        finally
        {
            _lifetime.Dispose();
            _shutdownComplete = true;
            if (closeWindow) Close();
        }
    }

    private void ChainSubscription_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized || _replacingChoices is not null) return;
        if (_dataLoaded) _unresolvedChain.SelectSubscription((ChainSubscription.SelectedItem as SubscriptionRecord)?.Id);
        ChainNode.ItemsSource = (ChainSubscription.SelectedItem as SubscriptionRecord)?.Nodes;
        ChainNode.SelectedIndex = -1;
        RefreshChainPlaceholders();
        MarkSettingsDirty();
    }
    private void ChainNode_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized || _replacingChoices is not null) return;
        if (_dataLoaded) _unresolvedChain.SelectNode((ChainNode.SelectedItem as ProxyNode)?.Id);
        RefreshChainPlaceholders();
        MarkSettingsDirty();
    }

    private void NetworkAddressChanged(object? sender, EventArgs e) => QueueNetworkCheck();

    private void QueueNetworkCheck()
    {
        // Capture the volatile endpoint at the raw network/resume event. A
        // queued dispatcher callback must not acquire a later session.
        if (_model.ActiveConnection is not { } endpoint) return;
        _networkEventDispatch.Request(endpoint);
    }

    private async void ScheduleNetworkCheck(ConnectionEndpoint expected)
    {
        if (_closed || _shuttingDown || _model.IsPreviewSession ||
            !ReferenceEquals(expected, _model.ActiveConnection)) return;
        var previous = _networkCancellation;
        var cancellation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        _networkCancellation = cancellation;
        DiagnosticEvidenceIdentity? lease = null;
        bool StillCurrent() => !_closed && !_shuttingDown && !cancellation.IsCancellationRequested &&
            ReferenceEquals(_networkCancellation, cancellation) && lease is not null && _model.IsCurrentNetworkEvidence(lease);
        try
        {
            previous?.Cancel();
            lease = _model.InvalidateNetworkEvidence(expected);
            if (lease is null || !StillCurrent()) return;
            await Task.Delay(2500, cancellation.Token);
            // Keep the existing debounce and wait. An owned old event cannot
            // follow a reconnect or a newer revision into another check.
            while (_busy && StillCurrent()) await Task.Delay(500, cancellation.Token);
            if (!StillCurrent()) return;
            await _model.RecheckAsync(cancellation.Token, lease);
        }
        catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { }
        catch (Exception error)
        {
            System.Diagnostics.Debug.WriteLine("Scheduled network check failed: " + error.GetType().Name);
            try
            {
                if (StillCurrent()) MessageText.Text = L.T("网络核验失败，可手动重新连接；未改走直连。");
            }
            catch (Exception viewError)
            { System.Diagnostics.Debug.WriteLine("Network check feedback unavailable: " + viewError.GetType().Name); }
        }
        finally
        {
            if (ReferenceEquals(_networkCancellation, cancellation)) _networkCancellation = null;
            cancellation.Dispose();
        }
    }

    private async void RecheckNetwork_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown) return;
        await RunCancellableAsync(async token =>
        {
            var lease = _model.CaptureNetworkEvidence();
            if (lease is null) { Toast(L.T("请先连接代理"), MessageKind.Warning); return; }
            await _model.RecheckAsync(token, lease);
            if (_closed || _shuttingDown || token.IsCancellationRequested || !_model.IsCurrentNetworkEvidence(lease)) return;
            var health = _model.Health;
            if (ConnectPage.Visibility == Visibility.Visible)
            {
                // The live heading and inline explanation are the direct
                // feedback on Home. Clear a prior floating notice instead.
                MessageText.Text = "";
                UpdateStatus();
            }
            else if (health == ConnectionHealthState.Reachable) Toast(L.T("网络连通性已确认"), MessageKind.Success);
            else if (health is ConnectionHealthState.ProxyUnconfirmed or ConnectionHealthState.TunUnconfirmed)
                Toast(L.T("连接检测未确认；可在首页查看详情。"), MessageKind.Warning);
        });
    }

    private async void ReconnectNetwork_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || TryCancelReconnectStop() || _busy) return;
        await ConnectTransitionAsync(reconnect: true);
    }
}
