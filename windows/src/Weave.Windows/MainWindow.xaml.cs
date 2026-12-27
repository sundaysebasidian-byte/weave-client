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
    private readonly CancellationTokenSource _lifetime = new();
    private bool _busy;
    private bool _initialized;
    private string _page = "0";
    private readonly Dictionary<string, double> _scrollOffsets = new();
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
    private bool _hiddenToTray;
    private bool _dataLoaded;
    private bool _initialReadRunning;
    private readonly DomainRuleDraft _domainDraft = new();
    private readonly UnresolvedChainSelection _unresolvedChain = new();
    private Preferences? _lastPreferenceView;
    private DnsPreferenceSelection _savedDnsPreference = new((int)DnsProfile.Privacy, "");
    private readonly TaskCompletionSource _dataReady = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private bool _settingsDirty;
    private bool _connectAccent = true;
    private readonly Style? _accentConnectStyle;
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
    private static readonly string[] AcceleratorPages = { "0", "2", "1", "3", "4", "5" };
    // AdaptiveTrigger in MainWindow.xaml switches to the compact layout below this many effective pixels of client width.
    // The preview window's outer width includes ~16 px of frame, so 640 lands at ~624 and stays under the threshold.
    private const double CompactLayoutThreshold = 720;
    private const double CompactPreviewWidth = 640;
    // The home tiles sit side by side once each column keeps its 330 px minimum: rail 72 + page padding 34 + gap 12 + 2.4 x 330.
    private const double HomeSideBySideMinWidth = 910;

    public MainWindow()
    {
        LoadLanguage();
        InitializeComponent();
        _accentConnectStyle = ConnectButton.Style;
        foreach (var tile in new ContentControl[] { ConnectionHero, TrafficTile, ExitCard, ConnectionNote, SubscriptionsPanel, NodesPanel, SettingsPanel, BehaviorCard, NetworkSettingsCard, PrivacySettingsCard, RoutesPanel, DiagnosticsPanel, TransferPanel })
        {
            tile.Shadow = new Microsoft.UI.Xaml.Media.ThemeShadow();
            tile.Translation = new System.Numerics.Vector3(0, 0, tile == ConnectionHero ? 10 : 5);
        }
        InitializeChrome();
        BuildPages();
        _accentReceiveStyle = ReceiveButton.Style;
        // Once a preview is waiting, its confirm button is the card's primary action; "receive" steps back to a neutral button.
        ReceiveConfirmArea.RegisterPropertyChangedCallback(UIElement.VisibilityProperty, (_, _) =>
        {
            if (ReceiveConfirmArea.Visibility == Visibility.Visible) ReceiveButton.ClearValue(FrameworkElement.StyleProperty);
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
        _model.StatusChanged += (_, _) => DispatcherQueue.TryEnqueue(() => { if (!_closed) UpdateStatus(); });
        _model.SubscriptionReplacing += CaptureReplacementChoices;
        _model.SubscriptionReplaced += RestoreReplacementChoices;
        _model.Subscriptions.CollectionChanged += (_, _) => UpdateEmptyStates();
        _model.AppRoutes.CollectionChanged += (_, _) => UpdateEmptyStates();
        InitializeAppearanceControls();
        LanguageSelector.SelectedIndex = L.Language == "en" ? 1 : 0;
        RootGrid.Language = L.Language;
        RoutingSelector.ItemsSource = new[] { L.T("规则"), L.T("全局"), L.T("直连") };
        RoutingSelector.SelectedIndex = 0;
        DnsSelector.ItemsSource = new[] { L.T("加密 DNS"), L.T("广告过滤"), L.T("家庭过滤"), L.T("自订 DNS") };
        DnsSelector.SelectedIndex = 0;
        SubscriptionComboBox.ItemsSource = _model.Subscriptions;
        SubscriptionListView.ItemsSource = _model.Subscriptions;
        RouteSubscriptionComboBox.ItemsSource = _model.Subscriptions;
        ChainSubscription.ItemsSource = _model.Subscriptions;
        RouteListView.ItemsSource = _model.AppRoutes;
        RouteTargetModeComboBox.ItemsSource = new[] { L.T("自动测速"), L.T("固定节点"), L.T("直连"), L.T("阻止") };
        RouteTargetModeComboBox.SelectedIndex = 0;
        LoadAndApplyAppearance();

        Closed += MainWindow_Closed;
        _tray = new TrayIcon(WindowNative.GetWindowHandle(this),
            CurrentTrayState,
            () => DispatcherQueue.TryEnqueue(ShowFromTray),
            () => DispatcherQueue.TryEnqueue(TrayToggleConnection),
            () => DispatcherQueue.TryEnqueue(async () => await ShutdownAsync(closeWindow: true)),
            () => DispatcherQueue.TryEnqueue(ScheduleNetworkCheck),
            message => DispatcherQueue.TryEnqueue(() => { ShowFromTray(); Toast(message, MessageKind.Warning); }));
        System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged += NetworkAddressChanged;
        AppWindow.Closing += async (_, args) =>
        {
            if (_shutdownComplete) return;
            args.Cancel = true;
            if (_closeToTray && _tray?.Available == true && !_shuttingDown) { _hiddenToTray = true; StopSampling(); SyncDashboardTelemetry(); Knot.StopWeaving(); AppWindow.Hide(); return; }
            await ShutdownAsync(closeWindow: true);
        };
        // Minimising pauses sampling; restoring (which activates the window) resumes it.
        AppWindow.Changed += (_, _) =>
        {
            var minimized = IsMinimized();
            if (minimized == _minimized) return;
            _minimized = minimized;
            DispatcherQueue.TryEnqueue(UpdateSampling);
        };
        Activated += (_, _) => { if (!_closed) UpdateSampling(); };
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
            SubscriptionsPanel.IsEnabled = NodesPanel.IsEnabled = ReceiveButton.IsEnabled = ShareStartButton.IsEnabled = true;
            DomainRulesBox.IsEnabled = DomainRuleSaveButton.IsEnabled = true;
            RouteReadWarning.Visibility = Visibility.Collapsed;
            RouteSaveButton.IsEnabled = ChooseExecutableButton.IsEnabled = true;
            ConnectButton.IsEnabled = !_busy;
            RefreshHealthRings();
            UpdateEmptyStates();
            if (PreviewFixtures.Connected) EnterPreviewSession();
            UpdateStatus();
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
        ClearQualityReport();
        NodeComboBox.ItemsSource = (SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Nodes;
        NodeComboBox.SelectedItem = null;
        _missingFixedNodeId = null;
        if (SubscriptionComboBox.SelectedItem is not null) _missingSubscriptionId = null;
        NodeComboBox.PlaceholderText = L.T("自动选择 · 最低延迟");
        RefreshQuickNodes();
        UpdateDashboard();
        MarkSettingsDirty();
        // Keep the library highlight in step when the subscription is picked on the connect page.
        if (SubscriptionComboBox.SelectedItem is SubscriptionRecord picked)
            SyncVisibleLibraryExit(picked);
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern uint GetDpiForWindow(IntPtr hwnd);

    private void SubscriptionListView_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized || _applyingSubscriptionSearch || _replacingChoices is not null) return;
        if (e.AddedItems.FirstOrDefault() is SubscriptionRecord selected)
        {
            SubscriptionComboBox.SelectedItem = selected;
            ShowNodes(selected.Nodes);
        }
    }

    private void RouteSubscriptionComboBox_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized) return;
        RouteNodeComboBox.ItemsSource = (RouteSubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Nodes;
        RouteNodeComboBox.SelectedItem = null;
    }

    private void RouteTargetModeComboBox_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized) return;
        RouteNodeComboBox.IsEnabled = RouteTargetModeComboBox.SelectedIndex == 1;
        RouteSubscriptionComboBox.IsEnabled = RouteTargetModeComboBox.SelectedIndex is 0 or 1;
        if (RouteTargetModeComboBox.SelectedIndex != 1)
        {
            RouteNodeComboBox.SelectedItem = null;
        }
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
            var subscription = RouteSubscriptionComboBox.SelectedItem as SubscriptionRecord;
            var target = mode switch
            {
                2 => RouteTarget.Direct(),
                3 => RouteTarget.Block(),
                1 when subscription is not null && RouteNodeComboBox.SelectedItem is ProxyNode node =>
                    RouteTarget.Fixed(subscription.Id, node.Id),
                0 when subscription is not null => RouteTarget.Automatic(subscription.Id),
                _ => throw new InvalidDataException(L.T("自动或固定节点分流需要先选择订阅；固定节点还需要选择节点")),
            };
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
        if (_busy || sender is not Button { Tag: string processName }) return;
        await RunActionAsync(async () =>
        {
            await _model.RemoveRouteAsync(processName);
            MarkSettingsDirty();
            MessageText.Text = L.F($"已删除 {processName} 的分流规则；重新连接后生效");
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
        await RunCancellableAsync(async token =>
        {
            var record = await ImportAndSelectNewAsync(() => _model.ImportTextAsync(
                SubscriptionNameBox.Text,
                "clipboard://manual",
                SubscriptionTextBox.Text,
                token));
            MessageText.Text = L.F($"已导入 {record.Name}，发现 {record.Nodes.Count} 个节点");
        });
    }

    private async void ImportUrlButton_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        await RunCancellableAsync(async token =>
        {
            var record = await ImportAndSelectNewAsync(() => _model.ImportUrlAsync(
                SubscriptionNameBox.Text,
                SubscriptionUrlBox.Text,
                token));
            MessageText.Text = L.F($"已导入 {record.Name}，发现 {record.Nodes.Count} 个节点");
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
            var record = await ImportAndSelectNewAsync(() => _model.ImportFileAsync(SubscriptionNameBox.Text, path, token));
            MessageText.Text = L.F($"已导入 {record.Name}，发现 {record.Nodes.Count} 个节点");
        });
    }

    private async void ConnectButton_Click(object sender, RoutedEventArgs e)
    {
        if (_connectCancellation is not null) { _connectCancellation.Cancel(); return; }
        if (_busy) return;
        if (_model.IsConnected)
        {
            await RunActionAsync(async () =>
            {
                await _model.DisconnectAsync();
                ConnectButton.Content = L.T("连接");
                MessageText.Text = L.T("已停止本地内核。请确认系统网络已恢复。");
                UpdateStatus();
            });
            return;
        }

        if (!_dataLoaded)
        {
            MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。");
            return;
        }
        if (RejectUnavailableLibrary()) return;
        if (RoutingSelector.SelectedIndex == 0 && _domainDraft.Differs(DomainRulesBox.Text))
        {
            MessageText.Text = L.T("自订域名规则有未保存的修改。请先在分流页保存或恢复原文，再连接。");
            return;
        }
        var subscription = SubscriptionComboBox.SelectedItem as SubscriptionRecord;
        if (RoutingSelector.SelectedIndex != 2 && _missingFixedNodeId is not null)
        {
            MessageText.Text = L.T("原固定节点已移除，请重新选择；不会自动切换出口");
            return;
        }
        if (RoutingSelector.SelectedIndex != 2 && subscription is null)
        {
            // Nothing to connect to yet: open the same Add surface used by the library.
            NavigateTo("1"); SetImportOpen(true);
            MessageText.Text = L.T("请先导入并选择订阅");
            return;
        }

        if (!ValidateDnsBeforeConnection()) return;
        if (!TrySavePreferences()) return;
        await RunActionAsync(async () =>
        {
            using var connection = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
            connection.CancelAfter(TimeSpan.FromSeconds(60));
            _connectCancellation = connection;
            ConnectButton.IsEnabled = true;
            ConnectButton.Content = L.T("取消连接");
            UpdateStatus();
            try
            {
            var node = NodeComboBox.SelectedItem as ProxyNode;
            _model.NetworkOptions = new WindowsNetworkOptions { Ipv6Enabled = Ipv6Toggle.IsOn,
                EnableTun = TunToggle.IsOn, ChinaDirect = ChinaDirectToggle.IsOn,
                GeoDataDirectory = Path.Combine(AppContext.BaseDirectory, "geodata"),
                DomainRules = RoutingSelector.SelectedIndex == 0 ? DomainRoute.Parse(_domainDraft.Committed) : Array.Empty<DomainRoute>(),
                ChainEntrySubscriptionId = ChainToggle.IsOn && RoutingSelector.SelectedIndex != 2 ? (ChainSubscription.SelectedItem as SubscriptionRecord)?.Id ?? throw new InvalidDataException(L.T("请选择入口订阅")) : null,
                ChainEntryNodeId = ChainToggle.IsOn && RoutingSelector.SelectedIndex != 2 ? (ChainNode.SelectedItem as ProxyNode)?.Id ?? throw new InvalidDataException(L.T("请选择入口节点")) : null,
                RoutingMode = (RoutingMode)Math.Max(0, RoutingSelector.SelectedIndex),
                BlockUdpStun = StunToggle.IsOn, CustomDnsEndpoint = CustomDnsBox.Text.Trim(),
                DnsProfile = (DnsProfile)Math.Max(0, DnsSelector.SelectedIndex) };
            await _model.ConnectAsync(subscription?.Id ?? "", node?.Id, connection.Token);
            _settingsDirty = false;
            ConnectButton.Content = L.T("断开连接");
            MessageText.Text = ConnectionHealth.Description(_model.Health);
            UpdateStatus();
            }
            finally { _connectCancellation = null; }
        });
    }

    private async Task RunActionAsync(Func<Task> action)
    {
        if (_closed) return;
        if (_busy) { Toast(L.T("操作正在进行，请稍候或按 Esc 取消。"), MessageKind.Warning); return; }
        _busy = true;
        BusyBar.Visibility = Visibility.Visible;
        ConnectButton.IsEnabled = ShareStartButton.IsEnabled = false;
        ImportPanel.IsEnabled = false;
        RoutesPanel.IsEnabled = false;
        SubscriptionsPanel.IsEnabled = false;
        try
        {
            await action();
        }
        catch (OperationCanceledException)
        {
            _messageKind = MessageKind.Warning;
            MessageText.Text = L.T("操作已取消或超时。连接超时请检查核心服务及防火墙；订阅超时请检查当前网络。");
        }
        catch (HttpRequestException)
        {
            _messageKind = MessageKind.Error;
            MessageText.Text = L.T("网络请求失败，请检查连接与订阅地址。未展示原始请求地址，以保护订阅凭据。");
        }
        catch (Exception exception)
        {
            _messageKind = MessageKind.Error;
            MessageText.Text = exception.Message;
        }
        finally
        {
            _busy = false;
            BusyBar.Visibility = Visibility.Collapsed;
            ConnectButton.IsEnabled = _model.IsConnected || (_dataLoaded && _model.LibraryViewUsable);
            ImportPanel.IsEnabled = _dataLoaded && _model.LibraryViewUsable;
            RoutesPanel.IsEnabled = _dataLoaded && _model.LibraryViewUsable;
            SubscriptionsPanel.IsEnabled = ShareStartButton.IsEnabled = _dataLoaded && _model.LibraryViewUsable;
            if (!_closed) UpdateStatus();
        }

        UpdateStatus();
    }

    // Imports, transfers and other cancellable work share one token that Esc and window close both cancel.
    private Task RunCancellableAsync(Func<CancellationToken, Task> action) => RunActionAsync(async () =>
    {
        using var operation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        _operationCancellation = operation;
        try { await action(operation.Token); }
        finally { _operationCancellation = null; }
    });

    private void UpdateStatus()
    {
        if (!ReferenceEquals(_observedBundle, _model.ActiveConnection) || _observedRevision != _model.NetworkRevision ||
            _observedConnected != _model.IsConnected)
        {
            ClearQualityReport();
            CancelActiveProbe();
            _activePrivacyDialog?.Hide();
            if (DiagnosticResults.ItemsSource is not null) _diagnosticsHistorical = true;
            if (SubscriptionNodesList.ItemsSource is NodeRow[] rows && rows.Any(row => row.Tested))
            {
                ShowNodes((SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Nodes);
                NodeTestText.Text = L.T("网络已变化，请重新测速");
            }
            _observedBundle = _model.ActiveConnection;
            _observedRevision = _model.NetworkRevision;
            _observedConnected = _model.IsConnected;
        }
        DiagnosticEvidenceText.Text = _diagnosticsHistorical ? L.T("历史结果：网络或节点已变化，请重新检测") :
            _diagnosticRunState == DiagnosticRunState.Incomplete ? L.T("检测未完成") :
            _diagnosticsMeasuredAt is { } measured ? L.T("检测时间") + " · " + measured.ToString("g", L.Language == "en" ? System.Globalization.CultureInfo.GetCultureInfo("en-US") : System.Globalization.CultureInfo.GetCultureInfo("zh-CN")) : "";
        var connecting = _connectCancellation is not null;
        ConnectButton.Content = connecting ? L.T("取消连接") : _model.IsConnected ? L.T("断开连接") : L.T("连接");
        if (!_model.IsConnected) _settingsDirty = false;
        UpdateDashboard();
        UpdateApplyBar();
        UpdateSampling();
        UpdateLibraryViewHold();
        _tray?.SetTip("Weave · " + _model.Status);
    }

    // Changes made while connected take effect on the next connection; offer to apply them in one click.
    private void MarkSettingsDirty()
    {
        if (!_initialized || _changingLanguage || _previewSettling || !_model.IsConnected) return;
        _settingsDirty = true;
        UpdateApplyBar();
    }
    private void UpdateApplyBar() => ApplyBar.IsOpen = _settingsDirty && _model.IsConnected && _model.LibraryViewUsable;
    private void Setting_Changed(object sender, RoutedEventArgs e) => MarkSettingsDirty();
    private void CustomDnsBox_TextChanged(object sender, TextChangedEventArgs e) => MarkSettingsDirty();

    private void AutomaticNode_Click(object sender, RoutedEventArgs e)
    {
        _missingFixedNodeId = null;
        NodeComboBox.SelectedItem = null;
        NodeComboBox.PlaceholderText = L.T("自动选择 · 最低延迟");
        SyncQuickSelection();
        UpdateDashboard();
        MarkSettingsDirty();
    }

    private void Navigate_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: string page }) return;
        NavigateTo(page);
    }
    private void Navigate_Checked(object sender, RoutedEventArgs e)
    {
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
        if (_connectCancellation is { } connection) connection.Cancel();
        else if (_operationCancellation is { } operation) operation.Cancel();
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
        else if (!wanted && _samplingCancellation is not null) StopSampling();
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

    private void StopSampling()
    {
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
                UpdateTrafficTexts();
                _messageKind = MessageKind.Error;
                MessageText.Text = error.Message;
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

    private TrayState CurrentTrayState() => new(_model.IsConnected, _connectCancellation is not null, !_dataLoaded || (!_model.LibraryViewUsable && !_model.IsConnected && _connectCancellation is null) || (_busy && _connectCancellation is null));

    private void ShowFromTray()
    {
        _hiddenToTray = false;
        AppWindow.Show();
        Activate();
        UpdateSampling();
    }

    private void TrayToggleConnection()
    {
        if (_closed) return;
        // Without a usable selection the connect attempt could only fail with a message nobody would see: show the window instead.
        if (!_model.IsConnected && _connectCancellation is null && RoutingSelector.SelectedIndex != 2 && SubscriptionComboBox.SelectedItem is null)
        {
            ShowFromTray();
            return;
        }
        ConnectButton_Click(this, new RoutedEventArgs());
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

    private async Task RefreshSubscriptionsAsync(SubscriptionRecord[] selected)
    {
        await RunCancellableAsync(async token =>
        {
            int updated = 0, unchanged = 0, failed = 0, skipped = 0;
            try
            {
                foreach (var record in selected)
                {
                    token.ThrowIfCancellationRequested();
                    // A superseded instance never fetches by a reused provider ID.
                    if (!_model.IsCurrentProfileReference(record)) { skipped++; continue; }

                    // Retire the prior terminal label before this attempt. If
                    // cancellation/commit failure prevents an acknowledgement, it
                    // must not become a new remote failure or keep an old result.
                    RetireRefreshPresentation(record);
                    token.ThrowIfCancellationRequested();
                    var (outcome, subject) = await UpdateSubscriptionWithReviewAsync(
                        record, record.Name, record.Source, token, refreshOnly: true);
                    // Remember a model-acknowledged save BEFORE checking caller
                    // cancellation. Do not invent an outcome for an unknown attempt.
                    if (outcome == ProfileRefreshResult.Updated) updated++;
                    token.ThrowIfCancellationRequested();
                    ReportRefreshPresentation(subject, outcome);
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
                _messageKind = MessageKind.Warning;
                MessageText.Text = L.F($"订阅刷新已取消。已确认保存 {updated} 份；未获得结果的刷新未记为失败。");
                return;
            }
            if (failed > 0) _messageKind = MessageKind.Warning;
            MessageText.Text = L.F($"已更新 {updated} · 无变化 {unchanged} · 跳过 {skipped} · 失败 {failed}");
        });
    }

    private async void EditSubscription_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        if (SubscriptionListView.SelectedItems.Count != 1) { MessageText.Text = L.T("编辑时请只选择一份订阅"); return; }
        var record = (SubscriptionRecord)SubscriptionListView.SelectedItems[0];
        var name = new TextBox { Header = L.T("名称"), Text = record.Name };
        var url = new TextBox { Header = L.T("订阅链接（保存后重新获取）"), Text = record.Source,
            IsEnabled = record.Source.StartsWith("https://", StringComparison.OrdinalIgnoreCase) };
        var panel = new StackPanel { Spacing = 16 };
        panel.Children.Add(name); panel.Children.Add(url);
        var dialog = new ContentDialog { Title = L.T("编辑订阅"), Content = panel, PrimaryButtonText = L.T("保存"),
            CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
            DefaultButton = ContentDialogButton.Primary };
        if (await dialog.ShowAsync() == ContentDialogResult.Primary)
            await RunCancellableAsync(async token => {
                bool acknowledgedSave = false;
                try
                {
                    if (!_model.IsCurrentProfileReference(record))
                        throw new InvalidOperationException(L.T("订阅在预览期间已变化，请重新读取"));
                    RetireRefreshPresentation(record);
                    token.ThrowIfCancellationRequested();
                    var (result, subject) = await UpdateSubscriptionWithReviewAsync(record, name.Text, url.Text, token);
                    acknowledgedSave = result == ProfileRefreshResult.Updated;
                    token.ThrowIfCancellationRequested();
                    ReportRefreshPresentation(subject, result);
                    if (result != ProfileRefreshResult.Declined) MessageText.Text = L.T(acknowledgedSave ? "订阅已保存" : "已是最新");
                }
                catch (OperationCanceledException) when (token.IsCancellationRequested)
                {
                    _messageKind = MessageKind.Warning;
                    MessageText.Text = L.T(acknowledgedSave
                        ? "操作已取消，本次已确认保存的订阅仍然保留。"
                        : "订阅编辑已取消。已保存的修改不会回滚；未确认的结果不记为失败。");
                }
            });
    }

    private void NodeList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (SubscriptionNodesList.SelectedItem is NodeRow row) NodeComboBox.SelectedItem = row.Node;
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
        StopDiagnosticsButton.IsEnabled = _diagnosticsCancellation is { IsCancellationRequested: false };
        StopNodeTestButton.IsEnabled = _nodeProbeCancellation is { IsCancellationRequested: false };
    }

    private void CancelProbe(CancellationTokenSource? running)
    {
        running?.Cancel();
        UpdateProbeControls();
    }

    private void CancelActiveProbe() => CancelProbe(_diagnosticsCancellation ?? _nodeProbeCancellation);
    private void StopDiagnostics_Click(object sender, RoutedEventArgs e) => CancelProbe(_diagnosticsCancellation);
    private void StopNodeTest_Click(object sender, RoutedEventArgs e) => CancelProbe(_nodeProbeCancellation);

    private string PreferencesPath => Path.Combine(Path.GetDirectoryName(_themePath)!, "preferences.bin");
    private Preferences ReadPreferenceControls(string? explicitDomainDraft = null)
    {
        var chain = _unresolvedChain.ForStorage((ChainSubscription.SelectedItem as SubscriptionRecord)?.Id,
            (ChainNode.SelectedItem as ProxyNode)?.Id);
        return new Preferences((SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Id ?? _missingSubscriptionId,
            (NodeComboBox.SelectedItem as ProxyNode)?.Id ?? _missingFixedNodeId, RoutingSelector.SelectedIndex, DnsSelector.SelectedIndex,
            Ipv6Toggle.IsOn, StunToggle.IsOn, CustomDnsBox.Text.Trim(), TunToggle.IsOn, ChinaDirectToggle.IsOn, ChainToggle.IsOn,
            chain.Subscription, chain.Node, explicitDomainDraft ?? _domainDraft.Committed);
    }

    private bool ValidateDnsBeforeConnection()
    {
        if (DnsPreferenceDraft.CanConnect(DnsSelector.SelectedIndex, CustomDnsBox.Text)) return true;
        if (_hiddenToTray) ShowFromTray();
        NavigateTo("3");
        MessageText.Text = L.T("自订 DNS 必须是有效的 HTTPS 或 TLS 地址");
        // NavigateTo enqueues restoration of the page's old scroll offset.
        // Queue this after restoration so the invalid field is actually in view.
        DispatcherQueue.TryEnqueue(() =>
        {
            if (_closed || _page != "3" || DnsPreferenceDraft.CanConnect(DnsSelector.SelectedIndex, CustomDnsBox.Text)) return;
            CustomDnsBox.StartBringIntoView();
            CustomDnsBox.Focus(FocusState.Programmatic);
        });
        return false;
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
            var record = _model.Subscriptions.FirstOrDefault(item => item.Id == value.SubscriptionId);
            if (record is not null) { SubscriptionComboBox.SelectedItem = record; NodeComboBox.SelectedItem = record.Nodes.FirstOrDefault(node => node.Id == value.NodeId); }
            else if (value.SubscriptionId is not null) { SubscriptionComboBox.SelectedIndex = -1; _missingSubscriptionId = value.SubscriptionId; }
            _missingFixedNodeId = value.NodeId is not null && NodeComboBox.SelectedItem is null ? value.NodeId : null;
            NodeComboBox.PlaceholderText = L.T(_missingFixedNodeId is null ? "自动选择 · 最低延迟" : "原固定节点已移除，请重新选择；不会自动切换出口");
            SyncQuickSelection();
            RoutingSelector.SelectedIndex = Math.Clamp(value.Mode, 0, 2);
            DnsSelector.SelectedIndex = Math.Clamp(value.Dns, 0, 3);
            Ipv6Toggle.IsOn = value.Ipv6; StunToggle.IsOn = value.Stun; CustomDnsBox.Text = value.CustomDns;
            TunToggle.IsOn = value.Tun; ChinaDirectToggle.IsOn = value.ChinaDirect; ChainToggle.IsOn = value.Chain;
            ChainSubscription.SelectedItem = _model.Subscriptions.FirstOrDefault(item => item.Id == value.ChainSubscriptionId);
            ChainNode.SelectedItem = (ChainSubscription.SelectedItem as SubscriptionRecord)?.Nodes.FirstOrDefault(node => node.Id == value.ChainNodeId);
            _unresolvedChain.Restore(value.ChainSubscriptionId, value.ChainNodeId,
                (ChainSubscription.SelectedItem as SubscriptionRecord)?.Id, (ChainNode.SelectedItem as ProxyNode)?.Id);
            RefreshChainPlaceholders();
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
        Knot.StopRenderingForShutdown();
        TrySavePreferences();
        _closed = true;
        StopUptimeTimer();
        System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged -= NetworkAddressChanged;
        _networkCancellation?.Cancel();
        _tray?.Dispose();
        _minSize?.Dispose();
        _lifetime.Cancel();
        StopSampling();
        try { await Task.WhenAll(StopShareAsync(), _model.DisposeAsync().AsTask(), _subscriptionExport ?? Task.CompletedTask, _diagnosticSaveTask ?? Task.CompletedTask); }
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

    private void ValidateRules_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        if (!_dataLoaded)
        {
            MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。");
            return;
        }
        try
        {
            var count = _domainDraft.ValidateAndSave(DomainRulesBox.Text, text => TrySavePreferences(text));
            if (count is null) return;
            MarkSettingsDirty();
            MessageText.Text = count == 1 ? L.T("已保存 1 条规则，重新连接后生效") : L.F($"已保存 {count.Value} 条规则，重新连接后生效");
        }
        catch (InvalidDataException error) { MessageText.Text = error.Message; }
    }

    private void NetworkAddressChanged(object? sender, EventArgs e)
        => DispatcherQueue.TryEnqueue(ScheduleNetworkCheck);

    private async void ScheduleNetworkCheck()
    {
        if (_closed || !_model.IsConnected) return;
        _networkCancellation?.Cancel();
        var cancellation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        _networkCancellation = cancellation;
        _model.InvalidateNetworkEvidence();
        try
        {
            await Task.Delay(2500, cancellation.Token);
            // Wait for an in-flight import/connect instead of abandoning the recheck.
            while (_busy) await Task.Delay(500, cancellation.Token);
            await _model.RecheckAsync(cancellation.Token);
        }
        catch (OperationCanceledException) { }
        catch (Exception) { if (!_closed) MessageText.Text = L.T("网络核验失败，可手动重新连接；未改走直连。"); }
        finally
        {
            if (ReferenceEquals(_networkCancellation, cancellation)) _networkCancellation = null;
            cancellation.Dispose();
        }
    }

    private async void RecheckNetwork_Click(object sender, RoutedEventArgs e)
    {
        if (!_model.IsConnected) { Toast(L.T("请先连接代理"), MessageKind.Warning); return; }
        await RunCancellableAsync(async token =>
        {
            await _model.RecheckAsync(token);
            var health = _model.Health;
            if (health == ConnectionHealthState.Reachable) Toast(L.T("网络连通性已确认"), MessageKind.Success);
            else if (health is ConnectionHealthState.ProxyUnconfirmed or ConnectionHealthState.TunUnconfirmed)
                Toast(ConnectionHealth.Description(health), MessageKind.Warning);
        });
    }

    private async void ReconnectNetwork_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        if (_busy) return;
        if (!ValidateDnsBeforeConnection()) return;
        var stopped = false;
        await RunActionAsync(async () => { await _model.DisconnectAsync(); stopped = true; });
        if (stopped && !_closed) ConnectButton_Click(sender, e);
    }
}
