using System.Security;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>What keeps Weave running without a person at the window: starting with Windows, connecting, reconnecting and stopping on time.</summary>
public sealed partial class MainWindow
{
    private readonly ConnectionRetry _retry = new(TimeProvider.System);
    private readonly TimedDisconnect _timedDisconnect = new(TimeProvider.System);
    // Pending from the moment a retry is planned until it starts, so that the connect button can cancel it.
    private CancellationTokenSource? _retryWait;
    private DispatcherQueueTimer? _timedDisconnectTimer;
    private Exception? _connectFailure;
    private bool _connectTimedOut, _retryAttempt, _autoConnect, _dailySettingsReady;

    private static string AutoConnectPath => Path.Combine(AppPaths.DataRoot, "auto-connect.txt");
    // Previews and automated checks use their own data folder and must not touch this user's Windows settings.
    private static bool OwnsWindowsSettings => string.IsNullOrEmpty(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT"));

    private void LoadDailySettings()
    {
        try { _autoConnect = File.Exists(AutoConnectPath) && File.ReadAllText(AutoConnectPath).Trim() == "1"; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        AutoConnectToggle.IsOn = _autoConnect;
        try
        {
            if (OwnsWindowsSettings) { SignInStartEntry.Refresh(); SignInStartToggle.IsOn = SignInStartEntry.Enabled; }
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or SecurityException) { }
        _dailySettingsReady = true;
    }

    private void SignInStart_Toggled(object sender, RoutedEventArgs e)
    {
        if (!_dailySettingsReady || !OwnsWindowsSettings) return;
        try { if (SignInStartEntry.Enabled != SignInStartToggle.IsOn) SignInStartEntry.Set(SignInStartToggle.IsOn); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or SecurityException)
        {
            _dailySettingsReady = false;
            SignInStartToggle.IsOn = !SignInStartToggle.IsOn;
            _dailySettingsReady = true;
            Toast(L.T("无法更改启动设置，可能由管理员管理。"), MessageKind.Warning);
        }
    }

    private void AutoConnect_Toggled(object sender, RoutedEventArgs e)
    {
        if (!_dailySettingsReady || AutoConnectToggle.IsOn == _autoConnect) return;
        try
        {
            AtomicFile.WriteAllBytes(AutoConnectPath, AutoConnectToggle.IsOn ? "1"u8 : "0"u8);
            _autoConnect = AutoConnectToggle.IsOn;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            AutoConnectToggle.IsOn = _autoConnect;
            Toast(L.T("设置未能保存。"), MessageKind.Warning);
        }
    }

    /// <summary>False when there is no tray icon to open the window from.</summary>
    internal bool StartInTray()
    {
        if (_tray?.Available != true) return false;
        _hiddenToTray = true;
        TrackHiddenMemory();
        return true;
    }

    // ---------------------------------------------------------------- connecting without a person

    private bool RetryPending => _retryWait is not null;

    private bool HasExitSelection => ConnectionInputPreflight.HasExitSelection((RoutingMode)RoutingSelector.SelectedIndex,
        SubscriptionComboBox.SelectedItem as SubscriptionRecord, _namedDefaultId);

    private void ConnectOnOpen()
    {
        if (!_autoConnect || _model.IsPreviewSession || _model.IsConnected) return;
        // Nothing to connect to yet: opening Weave is then the way to import something.
        if (!HasExitSelection) return;
        _retry.Reset();
        _ = RetryAsync(TimeSpan.Zero);
    }

    // Raised by the core itself, never by a stop that Weave asked for.
    private async void CoreLost()
    {
        var starting = _connectCancellation is not null;
        while (_busy && !_closed) await Task.Delay(500);
        // A start that failed has already told the person why, or plans its own next attempt.
        if (_closed || _shuttingDown || _model.IsConnected || RetryPending || starting && _connectFailure is not null ||
            InstallerRequiresWindowExit()) return;
        PlanRetry();
    }

    private void PlanRetry()
    {
        if (_retry.Next() is { } delay) { _ = RetryAsync(delay); return; }
        MessageText.Text = L.T("连接已断开，多次重连没有成功。");
        _tray?.Notify(L.T("连接已断开"), L.T("多次重连没有成功，点按打开 Weave。"));
    }

    private async Task RetryAsync(TimeSpan delay)
    {
        using var wait = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        _retryWait = wait;
        try
        {
            UpdateStatus();
            await Task.Delay(delay, wait.Token);
            while (_busy) await Task.Delay(500, wait.Token);
        }
        catch (OperationCanceledException) { return; }
        finally
        {
            if (ReferenceEquals(_retryWait, wait)) _retryWait = null;
            if (!_closed && !_shuttingDown) UpdateStatus();
        }
        if (_closed || _shuttingDown || _model.IsConnected || _busy) return;
        _connectFailure = null;
        _retryAttempt = true;
        try { await ConnectTransitionAsync(reconnect: false); }
        finally { _retryAttempt = false; }
        if (_closed || _shuttingDown || _model.IsConnected) return;
        if (_connectFailure is { } failure && ConnectionRetry.Helps(failure, _connectTimedOut)) PlanRetry();
    }

    private bool CancelRetry()
    {
        if (_retryWait is not { } wait) return false;
        _retryWait = null;
        wait.Cancel();
        return true;
    }

    // ---------------------------------------------------------------- timed disconnect

    private void HomeMenu_Opening(object? sender, object e)
    {
        TimedDisconnectMenu.Items.Clear();
        TimedDisconnectMenu.IsEnabled = _model.IsConnected;
        foreach (var minutes in TimedDisconnect.Minutes)
        {
            var item = new MenuFlyoutItem { Text = minutes < 60 ? L.F($"{minutes} 分钟后") : L.F($"{minutes / 60} 小时后") };
            item.Click += (_, _) => { if (_model.IsConnected) { _timedDisconnect.Set(minutes); WatchTimedDisconnect(); UpdateStatus(); } };
            TimedDisconnectMenu.Items.Add(item);
        }
        if (_timedDisconnect.At is null) return;
        var cancel = new MenuFlyoutItem { Text = L.T("取消定时") };
        cancel.Click += (_, _) => { ClearTimedDisconnect(); UpdateStatus(); };
        TimedDisconnectMenu.Items.Add(new MenuFlyoutSeparator());
        TimedDisconnectMenu.Items.Add(cancel);
    }

    private void WatchTimedDisconnect()
    {
        _timedDisconnectTimer ??= CreateTimedDisconnectTimer();
        _timedDisconnectTimer.Stop();
        if (_timedDisconnect.At is null) return;
        _timedDisconnectTimer.Interval = _timedDisconnect.NextLook;
        _timedDisconnectTimer.Start();
    }

    private DispatcherQueueTimer CreateTimedDisconnectTimer()
    {
        var timer = DispatcherQueue.CreateTimer();
        timer.IsRepeating = false;
        timer.Tick += async (_, _) =>
        {
            if (_closed || _shuttingDown || _timedDisconnect.At is null) return;
            if (!_timedDisconnect.Due || _busy && _connectCancellation is null) { WatchTimedDisconnect(); return; }
            _connectCancellation?.Cancel();
            CancelRetry();
            if (_busy) { WatchTimedDisconnect(); return; }
            ClearTimedDisconnect();
            if (!_model.IsConnected) { UpdateStatus(); return; }
            await DisconnectFromUserAsync();
            if (!_closed && !_model.IsConnected) _tray?.Notify(L.T("已定时断开"), L.T("流量不再经过 Weave。"));
        };
        return timer;
    }

    private void ClearTimedDisconnect()
    {
        _timedDisconnect.Clear();
        _timedDisconnectTimer?.Stop();
    }

    private string UptimeText(TimeSpan elapsed) => _timedDisconnect.At is { } at
        ? RateFormat.Clock(elapsed) + " · " + L.F($"{at.ToLocalTime():HH:mm} 断开") : RateFormat.Clock(elapsed);
}
