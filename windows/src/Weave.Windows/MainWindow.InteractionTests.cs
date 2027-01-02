using System.Diagnostics;
using Microsoft.UI.Xaml;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    // The UI self-test runs only in an explicit capture with an isolated data root.
    // Two local tokens are enough to guard both directions; no node or website is contacted.
    private void CheckProbeCancellationControls()
    {
        if (_busy || _diagnosticsCancellation is not null || _nodeProbeCancellation is not null)
            throw new InvalidOperationException("Expected idle probe controls.");
        using var network = new CancellationTokenSource();
        using var nodes = new CancellationTokenSource();
        try
        {
            _diagnosticsCancellation = network;
            UpdateProbeControls();
            if (RunDiagnosticsButton.IsEnabled || TestNodesButton.IsEnabled ||
                !StopDiagnosticsButton.IsEnabled || StopNodeTestButton.IsEnabled)
                throw new InvalidOperationException("Incorrect network probe controls.");
            TestNodes_Click(this, new RoutedEventArgs()); // a queued start from the other page is harmless
            StopNodeTest_Click(this, new RoutedEventArgs());
            if (network.IsCancellationRequested) throw new InvalidOperationException("Node controls stopped the network check.");
            StopDiagnostics_Click(this, new RoutedEventArgs());
            if (!network.IsCancellationRequested || StopDiagnosticsButton.IsEnabled) throw new InvalidOperationException("Network Stop failed.");
            _diagnosticsCancellation = null;
            _nodeProbeCancellation = nodes;
            UpdateProbeControls();
            if (RunDiagnosticsButton.IsEnabled || TestNodesButton.IsEnabled ||
                StopDiagnosticsButton.IsEnabled || !StopNodeTestButton.IsEnabled)
                throw new InvalidOperationException("Incorrect node probe controls.");
            StopDiagnostics_Click(this, new RoutedEventArgs());
            if (nodes.IsCancellationRequested) throw new InvalidOperationException("Network controls stopped the node scan.");
            CancelActiveProbe(); // shared Esc / genuine network change still cancels the open operation
            if (!nodes.IsCancellationRequested || StopNodeTestButton.IsEnabled) throw new InvalidOperationException("Global cancellation failed.");
        }
        finally { _diagnosticsCancellation = null; _nodeProbeCancellation = null; UpdateProbeControls(); }
        if (StopDiagnosticsButton.IsEnabled || StopNodeTestButton.IsEnabled || !RunDiagnosticsButton.IsEnabled || !TestNodesButton.IsEnabled)
            throw new InvalidOperationException("Idle probe controls did not recover.");
    }

    // Explicit acceptance mode, restricted to an isolated data directory and a capture run.
    private async Task CheckInteractionsAsync(string capture)
    {
        if (Environment.GetEnvironmentVariable("WEAVE_UI_SELF_TEST") != "1") return;
        if (string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT")))
            throw new InvalidOperationException("Interaction acceptance requires isolated user data.");
        DesktopFilePicker.CheckNativeLayout();
        CheckProbeCancellationControls();
        if (!_model.IsConnected)
        {
            var previousCapture = new ConnectionCapture(TunToggle.IsOn, SystemProxyToggle.IsOn);
            try
            {
                foreach (var index in new[] { 2, 3, 0, 1, 3, 2 })
                {
                    SelectCaptureMode(index);
                    var mode = ConnectionCapture.FromIndex(index);
                    var preferences = ReadPreferenceControls();
                    if (preferences.Tun != mode.Tun || preferences.UseSystemProxy != mode.SystemProxy ||
                        TunnelLabel.Text != L.T(mode.ShortKey))
                        throw new InvalidOperationException("Actual capture selection did not match the durable draft and home label.");
                }
            }
            finally { SelectCaptureMode(previousCapture.Index); }
            if (ReadPreferenceControls().UseSystemProxy != previousCapture.SystemProxy)
                throw new InvalidOperationException("Capture selection test failed to restore its own draft.");
        }
        var originalPage = _page;
        foreach (var page in AcceleratorPages)
        {
            NavigateTo(page);
            RootGrid.UpdateLayout();
            if (_pageElements[int.Parse(page)][0].Visibility != Visibility.Visible)
                throw new InvalidOperationException("Navigation did not show page " + page);
            if (_model.IsPreviewSession && _connectedAt.HasValue && !_hiddenToTray && !_minimized &&
                (_uptimeTimer?.IsRunning == true) != (page == "0"))
                throw new InvalidOperationException("Dashboard clock ran on the wrong page: " + page);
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
        // Existing explicit isolated native UI capture mode: exercise real
        // headline/layout for the unconfirmed presentation only, never a
        // synthetic claim about network health. Real relay proves health separately.
        var beforeLayoutPage = _page;
        NavigateTo("0");
        UpdateHeadline(3, empty:false, stopping:null, familyWarning:"", familyHelp:null);
        RootGrid.UpdateLayout();
        var unverifiedWidth = HeroState.ActualWidth;
        var unverifiedHeight = HeroState.ActualHeight;
        if (HeroState.Text != L.T("网络待确认") ||
            HomeDetail.Visibility != Visibility.Visible || string.IsNullOrWhiteSpace(HomeDetail.Text) ||
            unverifiedWidth <= 40 || unverifiedHeight <= 0 ||
            HeroState.DesiredSize.Width > unverifiedWidth + 1 ||
            unverifiedHeight > HeroState.LineHeight * 2 + 4 ||
            MessageBar.Opacity != 0 || !ConnectButton.IsHitTestVisible)
            throw new InvalidOperationException("Native unconfirmed headline or control layout failed.");
        // Exercise the real contextual control with explicitly synthetic
        // presentation values; neither action is invoked against a network.
        UpdateHomeRecoveryAction(3, ConnectionHealthState.ProxyUnconfirmed, stopping:false, canAct:true);
        RootGrid.UpdateLayout();
        if (HomeRecoveryAction.Visibility != Visibility.Visible || !HomeRecoveryAction.IsEnabled ||
            !Equals(HomeRecoveryAction.Content, L.T("重新检测网络")) ||
            HomeRecoveryAction.ActualWidth <= 40 || HomeRecoveryAction.ActualHeight <= 0 ||
            HomeRecoveryAction.DesiredSize.Width > HomeRecoveryAction.ActualWidth + 1 ||
            !ConnectButton.IsHitTestVisible)
            throw new InvalidOperationException("Native proxy-unconfirmed recovery action missing or clipped.");
        var recoveryWidth = HomeRecoveryAction.ActualWidth;
        var recoveryHeight = HomeRecoveryAction.ActualHeight;
        UpdateHomeRecoveryAction(3, ConnectionHealthState.TunUnconfirmed, stopping:false, canAct:true);
        RootGrid.UpdateLayout();
        if (HomeRecoveryAction.Visibility != Visibility.Visible || !HomeRecoveryAction.IsEnabled ||
            !Equals(HomeRecoveryAction.Content, L.T("检查系统代理")) ||
            HomeRecoveryAction.DesiredSize.Width > HomeRecoveryAction.ActualWidth + 1)
            throw new InvalidOperationException("Native TUN-unconfirmed action did not target the existing proxy panel.");
        UpdateHomeRecoveryAction(3, ConnectionHealthState.Unchecked, stopping:false, canAct:false);
        if (HomeRecoveryAction.Visibility != Visibility.Visible || HomeRecoveryAction.IsEnabled)
            throw new InvalidOperationException("Unavailable connection action was not disabled.");
        UpdateHomeRecoveryAction(3, ConnectionHealthState.Checking, stopping:false, canAct:true);
        if (HomeRecoveryAction.Visibility != Visibility.Collapsed || HomeRecoveryAction.IsEnabled)
            throw new InvalidOperationException("Recovery action visible while checking.");
        UpdateHomeRecoveryAction(3, ConnectionHealthState.ProxyUnconfirmed, stopping:true, canAct:true);
        if (HomeRecoveryAction.Visibility != Visibility.Collapsed)
            throw new InvalidOperationException("Recovery action visible while stopping.");
        UpdateHomeRecoveryAction(2, ConnectionHealthState.Reachable, stopping:false, canAct:true);
        if (HomeRecoveryAction.Visibility != Visibility.Collapsed || HomeRecoveryAction.IsEnabled)
            throw new InvalidOperationException("Recovery action visible for confirmed connection.");
        UpdateHomeRecoveryAction(0, ConnectionHealthState.Unchecked, stopping:false, canAct:true);
        if (HomeRecoveryAction.Visibility != Visibility.Collapsed)
            throw new InvalidOperationException("Recovery action visible while disconnected.");
        File.WriteAllText(capture + ".unverified-layout.txt", FormattableString.Invariant(
            $"Actual presentation only: unverified heading {unverifiedWidth:F1}x{unverifiedHeight:F1}; inline detail visible; contextual recovery action {recoveryWidth:F1}x{recoveryHeight:F1}; no floating status over home controls."));
        UpdateDashboard();
        NavigateTo(beforeLayoutPage);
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

        // A heartbeat on the UI dispatcher must keep running while the home page's thread is redrawn
        // for every frame of its animation.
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
            Strand.SetPresentationVisible(true);
            Strand.Show(StrandState.Weaving);
            await Task.Delay(1500);
            Strand.Show(StrandState.Connected);
            await Task.Delay(1200);
        }
        finally { timer.Stop(); Strand.Show(StrandState.Idle, animate: false); _dashState = -1; SyncDashboardTelemetry(); UpdateDashboard(); }
        if (ticks < 20 || maxGap > 500)
            throw new InvalidOperationException($"UI dispatcher stalled during animation: {ticks} ticks, {maxGap:F0} ms gap.");
        await CheckAppearanceAndUpdateRecoveryAsync(capture);
        File.WriteAllText(capture + ".interaction.txt", $"Navigation and busy recovery passed. UI heartbeat: {ticks} ticks, maximum gap {maxGap:F1} ms.");
    }
}
