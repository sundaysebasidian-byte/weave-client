using System.Collections.Specialized;
using System.ComponentModel;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;
using Windows.Networking.Connectivity;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private readonly ScheduledSubscriptionReviews _scheduledSubscriptions = new();
    private readonly System.Diagnostics.Stopwatch _subscriptionCheckClock = System.Diagnostics.Stopwatch.StartNew();
    private DispatcherQueueTimer? _subscriptionCheckTimer;
    private Task? _scheduledSubscriptionWork;
    private bool _subscriptionCheckInitialized, _subscriptionCheckSettingsInvalid, _subscriptionCheckDialogOpen;
    private readonly HashSet<SubscriptionRecord> _scheduleObserved = new(ReferenceEqualityComparer.Instance);
    private SubscriptionCheckSettingsStore SubscriptionCheckStore =>
        new(Path.Combine(AppPaths.DataRoot, "subscription-check-schedule.bin"), new WindowsDpapiProtector());

    private void InitializeScheduledSubscriptionChecks()
    {
        if (_subscriptionCheckInitialized) return;
        _subscriptionCheckInitialized = true;
        var options = SubscriptionCheckOptions.Off;
        try { options = SubscriptionCheckStore.Read(); }
        catch (Exception) { _subscriptionCheckSettingsInvalid = true; }
        _scheduledSubscriptions.Configure(options, _model.Subscriptions, _subscriptionCheckClock.Elapsed);
        _model.Subscriptions.CollectionChanged += ScheduledSubscriptionsChanged;
        RebindScheduledSubscriptionObservers();
        UpdateScheduledSubscriptionSurface();
        ArmScheduledSubscriptionCheck();
    }

    private void RebindScheduledSubscriptionObservers()
    {
        var current = _scheduledSubscriptions.Options.Enabled
            ? _model.Subscriptions.ToHashSet<SubscriptionRecord>(ReferenceEqualityComparer.Instance)
            : new HashSet<SubscriptionRecord>(ReferenceEqualityComparer.Instance);
        foreach (var departed in _scheduleObserved.Where(r => !current.Contains(r)).ToArray())
        {
            departed.PropertyChanged -= ScheduledSubscriptionRecordChanged;
            _scheduleObserved.Remove(departed);
        }
        foreach (var added in current)
            if (_scheduleObserved.Add(added)) added.PropertyChanged += ScheduledSubscriptionRecordChanged;
    }

    // The existing collection and name publication both run on the UI
    // dispatcher. Do not observe per-node traffic/quota/rank notifications.
    private void ScheduledSubscriptionsChanged(object? sender, NotifyCollectionChangedEventArgs args) =>
        QueueScheduledSubscriptionIdentityChanged();
    private void ScheduledSubscriptionRecordChanged(object? sender, PropertyChangedEventArgs args)
    {
        if (args.PropertyName == nameof(SubscriptionRecord.Name)) QueueScheduledSubscriptionIdentityChanged();
    }
    private void QueueScheduledSubscriptionIdentityChanged()
    {
        // This observer must not throw into an acknowledged vault publication.
        // The actual timer and review always recheck exact model identity too.
        try
        {
            if (DispatcherQueue.HasThreadAccess) ScheduledSubscriptionIdentityChanged();
            else DispatcherQueue.TryEnqueue(ScheduledSubscriptionIdentityChanged);
        }
        catch (Exception) { /* schedule observer never owns durable publication */ }
    }
    private void ScheduledSubscriptionIdentityChanged()
    {
        if (_closed || _shuttingDown || !_subscriptionCheckInitialized) return;
        RebindScheduledSubscriptionObservers();
        _scheduledSubscriptions.Synchronize(_model.Subscriptions, _subscriptionCheckClock.Elapsed);
        try
        {
            UpdateScheduledSubscriptionSurface();
            if (!_scheduledSubscriptions.Running && !_subscriptionCheckDialogOpen) ArmScheduledSubscriptionCheck();
        }
        catch (Exception) { StopScheduledSubscriptionTimer(); }
    }

    private static SubscriptionCheckNetwork CurrentSubscriptionCheckNetwork()
    {
        try
        {
            var profile = NetworkInformation.GetInternetConnectionProfile();
            if (profile is null || profile.GetNetworkConnectivityLevel() != NetworkConnectivityLevel.InternetAccess)
                return SubscriptionCheckNetwork.Unknown;
            var cost = profile.GetConnectionCost();
            if (cost is null || cost.NetworkCostType == NetworkCostType.Unknown || cost.OverDataLimit)
                return SubscriptionCheckNetwork.Unknown;
            return cost.NetworkCostType == NetworkCostType.Unrestricted && !cost.Roaming
                ? SubscriptionCheckNetwork.Unmetered : SubscriptionCheckNetwork.Metered;
        }
        catch (Exception) { return SubscriptionCheckNetwork.Unknown; }
    }

    private void StopScheduledSubscriptionTimer()
    {
        if (_subscriptionCheckTimer is not { } timer) return;
        _subscriptionCheckTimer = null;
        timer.Stop();
        timer.Tick -= ScheduledSubscriptionTick;
    }

    private void RetireScheduledSubscriptionChecks()
    {
        StopScheduledSubscriptionTimer();
        if (_subscriptionCheckInitialized)
        {
            _model.Subscriptions.CollectionChanged -= ScheduledSubscriptionsChanged;
            foreach (var record in _scheduleObserved) record.PropertyChanged -= ScheduledSubscriptionRecordChanged;
            _scheduleObserved.Clear();
        }
        // The normal shared lifetime cancellation drains any in-flight GET.
        // Clear all transient provider payload/reference state immediately.
        _scheduledSubscriptions.Configure(SubscriptionCheckOptions.Off, [], _subscriptionCheckClock.Elapsed);
    }

    private bool CanRunScheduledCheck() => !_closed && !_shuttingDown && _dataLoaded &&
        _model.LibraryViewUsable && !_model.IsPreviewSession && !PreviewFixtures.Demo;

    private void ArmScheduledSubscriptionCheck(TimeSpan? postpone = null)
    {
        StopScheduledSubscriptionTimer();
        if (!CanRunScheduledCheck() || !_scheduledSubscriptions.Options.Enabled) return;
        _scheduledSubscriptions.Synchronize(_model.Subscriptions, _subscriptionCheckClock.Elapsed);
        var delay = postpone ?? _scheduledSubscriptions.Delay(_subscriptionCheckClock.Elapsed);
        if (delay == Timeout.InfiniteTimeSpan) return;
        // A single one-shot timer, disabled entirely by default. No periodic
        // network polling when there is no due subscription or queue is full.
        var timer = DispatcherQueue.CreateTimer();
        timer.IsRepeating = false;
        timer.Interval = delay <= TimeSpan.Zero ? TimeSpan.FromSeconds(1) : delay;
        timer.Tick += ScheduledSubscriptionTick;
        _subscriptionCheckTimer = timer;
        timer.Start();
    }

    private void ScheduledSubscriptionTick(DispatcherQueueTimer sender, object args)
    {
        if (!ReferenceEquals(sender, _subscriptionCheckTimer)) return;
        StopScheduledSubscriptionTimer();
        if (!CanRunScheduledCheck()) return;
        if (_busy || _subscriptionCheckDialogOpen || RootGrid.XamlRoot is not { } root)
        { ArmScheduledSubscriptionCheck(TimeSpan.FromMinutes(5)); return; }
        // Never cover a dialog with a scheduled operation. Tray windows still
        // retain their app-owned root; no OS background service is installed.
        if (VisualTreeHelper.GetOpenPopupsForXamlRoot(root).Count != 0)
        { ArmScheduledSubscriptionCheck(TimeSpan.FromMinutes(5)); return; }
        _scheduledSubscriptions.Synchronize(_model.Subscriptions, _subscriptionCheckClock.Elapsed);
        var network = CurrentSubscriptionCheckNetwork();
        var ticket = _scheduledSubscriptions.TryBegin(_subscriptionCheckClock.Elapsed, idle: true, network);
        if (ticket is null)
        {
            UpdateScheduledSubscriptionSurface();
            ArmScheduledSubscriptionCheck(_scheduledSubscriptions.Delay(_subscriptionCheckClock.Elapsed) == TimeSpan.Zero
                ? TimeSpan.FromMinutes(5) : null);
            return;
        }
        _scheduledSubscriptionWork = RunScheduledSubscriptionCheckAsync(ticket);
    }

    private async Task RunScheduledSubscriptionCheckAsync(ScheduledCheckTicket ticket)
    {
        var outcome = ScheduledCheckOutcome.Cancelled;
        SubscriptionRecord? candidate = null;
        await RunCancellableAsync(async token =>
        {
            try
            {
                if (!CanRunScheduledCheck() ||
                    !ScheduledSubscriptionReviews.NetworkAllowed(_scheduledSubscriptions.Options, CurrentSubscriptionCheckNetwork()))
                    return;
                (outcome, candidate) = await _model.CheckScheduledProfileAsync(ticket.Subject, token);
                token.ThrowIfCancellationRequested();
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested)
            { outcome = ScheduledCheckOutcome.Cancelled; candidate = null; }
            catch (Exception)
            {
                // Scheduled failures never reveal provider URL or credentials
                // and never become a manual refresh/undo result.
                outcome = ScheduledCheckOutcome.Failed; candidate = null;
            }
        });
        if (_closed || _shuttingDown) return;
        _scheduledSubscriptions.Synchronize(_model.Subscriptions, _subscriptionCheckClock.Elapsed);
        if (!CanRunScheduledCheck()) { _scheduledSubscriptions.Configure(_scheduledSubscriptions.Options, [], _subscriptionCheckClock.Elapsed); UpdateScheduledSubscriptionSurface(); return; }
        _scheduledSubscriptions.Complete(ticket, outcome, candidate, _subscriptionCheckClock.Elapsed, DateTimeOffset.UtcNow);
        if (_scheduledSubscriptions.Options.ApplySafe && !_busy && _scheduledSubscriptions.TakeFresh(ticket) is { } prepared)
        {
            var settled = false;
            try { settled = await CommitScheduledReviewAsync(prepared, AppliesByItselfAsync, automatic: true); }
            finally
            {
                if (!settled) _scheduledSubscriptions.KeepForReview(prepared);
                _scheduledSubscriptions.FinishReview(prepared);
            }
            if (_closed || _shuttingDown) return;
        }
        UpdateScheduledSubscriptionSurface();
        ArmScheduledSubscriptionCheck();
    }

    private void UpdateScheduledSubscriptionSurface()
    {
        if (!_initialized || _closed) return;
        var options = _scheduledSubscriptions.Options;
        SubscriptionCheckLabel.Text = _subscriptionCheckSettingsInvalid
            ? L.T("自动检查设置需修复")
            : options.Enabled ? L.F($"自动检查 · 每 {options.Hours} 小时") : L.T("自动检查 · 关闭");
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(SubscriptionCheckSettingsButton, SubscriptionCheckLabel.Text);
        var pending = _scheduledSubscriptions.PendingCount;
        ReviewScheduledSubscriptionButton.Content = L.F($"审核待更新订阅 ({pending})");
        ReviewScheduledSubscriptionButton.Visibility = pending > 0 ? Visibility.Visible : Visibility.Collapsed;
        ReviewScheduledSubscriptionButton.IsEnabled = pending > 0 && !_scheduledSubscriptions.Running && _model.LibraryViewUsable;
        ScheduledSubscriptionStatus.Visibility = options.Enabled || _subscriptionCheckSettingsInvalid ? Visibility.Visible : Visibility.Collapsed;
        ScheduledSubscriptionStatus.Text = _subscriptionCheckSettingsInvalid ? L.T("自动检查偏好未能读取，检查仍保持关闭。保存新偏好可恢复。")
            : options.Enabled && !_model.LibraryViewUsable ? L.T("订阅暂不可用，自动检查已暂停。")
            : pending > 0 ? L.F($"{pending} 份已获取新版本；审核后才会替换现有订阅。")
            : _scheduledSubscriptions.LastOutcome switch
            {
                ScheduledCheckOutcome.Unchanged => L.T("上次自动检查未发现变化。"),
                ScheduledCheckOutcome.Failed => L.T("上次自动检查失败；原订阅未改变。"),
                ScheduledCheckOutcome.TooLarge => L.T("更新内容超过待审核缓存限制；可手动刷新。"),
                _ => options.ApplySafe ? L.T("仅在 Weave 运行时检查 HTTPS 订阅。") : L.T("仅在 Weave 运行时检查 HTTPS 订阅；不会自动替换。"),
            };
        if (_scheduledSubscriptions.OldestReviewAt is { } oldest)
            ScheduledSubscriptionStatus.Text += "\n" + L.F($"首份待审核内容获取于：{oldest.ToLocalTime():yyyy-MM-dd HH:mm}");
        else if (_scheduledSubscriptions.LastCheckedAt is { } checkedAt && !_subscriptionCheckSettingsInvalid)
            ScheduledSubscriptionStatus.Text += "\n" + L.F($"上次检查：{checkedAt.ToLocalTime():yyyy-MM-dd HH:mm}");
    }

    private async void SubscriptionCheckSettings_Click(object sender, RoutedEventArgs args)
    {
        if (_closed || _shuttingDown || _busy || _subscriptionCheckDialogOpen || !_dataLoaded ||
            _page != "1" || !_model.LibraryViewUsable || RootGrid.XamlRoot is not { } root) return;
        _subscriptionCheckDialogOpen = true;
        StopScheduledSubscriptionTimer();
        try
        {
            var current = _scheduledSubscriptions.Options;
            var choices = SubscriptionCheckOptions.Choices;
            var interval = new ComboBox { Header = L.T("自动检查间隔"), ItemsSource = choices.Select(h =>
                h == 0 ? L.T("关闭") : L.F($"每 {h} 小时")).ToArray(), SelectedIndex = Array.IndexOf(choices, current.Hours), HorizontalAlignment = HorizontalAlignment.Stretch };
            var unmetered = new CheckBox { Content = L.T("仅在非按流量计费网络检查"), IsChecked = current.UnmeteredOnly };
            var applySafe = new CheckBox { Content = new TextBlock { Text = L.T("直接应用安全的更新"), TextWrapping = TextWrapping.Wrap }, IsChecked = current.ApplySafe || !current.Enabled };
            var panel = new StackPanel { Spacing = 10 };
            panel.Children.Add(new TextBlock { Text = L.T("Weave 运行时按间隔检查 HTTPS 订阅。正在使用的节点会消失，或节点数大幅变化时，仍由你审核。"), TextWrapping = TextWrapping.Wrap });
            if (_subscriptionCheckSettingsInvalid)
                panel.Children.Add(new TextBlock { Text = L.T("旧自动检查偏好不可读。保存仅重置自动检查设置。"), TextWrapping = TextWrapping.Wrap });
            panel.Children.Add(interval); panel.Children.Add(applySafe); panel.Children.Add(unmetered);
            panel.Children.Add(new TextBlock { Text = L.T("取消非计费限制后，检查可能使用计费或漫游流量。未知网络仍不检查。"), TextWrapping = TextWrapping.Wrap });
            var dialog = new ContentDialog { Title = L.T("订阅自动检查"), Content = panel, PrimaryButtonText = L.T("保存"),
                CloseButtonText = L.T("取消"), DefaultButton = ContentDialogButton.Close, XamlRoot = root, RequestedTheme = RootGrid.ActualTheme };
            if (await dialog.ShowAsync() != ContentDialogResult.Primary || _closed || _shuttingDown || _busy ||
                !_dataLoaded || !_model.LibraryViewUsable || interval.SelectedIndex < 0 || interval.SelectedIndex >= choices.Length) return;
            var next = new SubscriptionCheckOptions(choices[interval.SelectedIndex], unmetered.IsChecked == true, applySafe.IsChecked == true);
            // Save only the independent schedule preference. Old connection
            // draft, provider vault, undo and routes are not touched.
            try { SubscriptionCheckStore.Write(next); }
            catch (Exception)
            { Toast(L.T("自动检查设置未能保存，原设置不变。"), MessageKind.Warning); return; }
            _subscriptionCheckSettingsInvalid = false;
            if (next != current)
            {
                _scheduledSubscriptions.Configure(next, _model.Subscriptions, _subscriptionCheckClock.Elapsed);
                RebindScheduledSubscriptionObservers();
            }
            Toast(L.T("自动检查设置已保存。"), MessageKind.Success);
        }
        finally
        {
            _subscriptionCheckDialogOpen = false;
            if (!_closed) { UpdateScheduledSubscriptionSurface(); ArmScheduledSubscriptionCheck(); }
        }
    }

    private async void ReviewScheduledSubscription_Click(object sender, RoutedEventArgs args)
    {
        if (_closed || _shuttingDown || _busy || _subscriptionCheckDialogOpen || !_dataLoaded ||
            _page != "1" || !_model.LibraryViewUsable || RootGrid.XamlRoot is null) return;
        var prepared = _scheduledSubscriptions.TakeNextReview(_model.Subscriptions, _subscriptionCheckClock.Elapsed);
        if (prepared is null) { UpdateScheduledSubscriptionSurface(); ArmScheduledSubscriptionCheck(); return; }
        StopScheduledSubscriptionTimer();
        UpdateScheduledSubscriptionSurface();
        var work = CommitScheduledReviewAsync(prepared, ConfirmSubscriptionReplacementAsync, automatic: false);
        _scheduledSubscriptionWork = work;
        try { await work; }
        finally
        {
            _scheduledSubscriptions.FinishReview(prepared);
            if (!_closed) { UpdateScheduledSubscriptionSurface(); ArmScheduledSubscriptionCheck(); }
        }
    }

    // One transaction for a person's review and for an automatic update. False means that the candidate still waits for a decision.
    private async Task<bool> CommitScheduledReviewAsync(PreparedSubscriptionReview prepared,
        Func<SubscriptionRecord, SubscriptionRecord, CancellationToken, Task<bool>> confirm, bool automatic)
    {
        var settled = false;
        await RunCancellableAsync(async token =>
        {
            var record = prepared.Ticket.Subject.Record;
            try
            {
                var receipt = await _model.ReviewScheduledProfileAsync(prepared,
                    () => !_closed && !_shuttingDown && _scheduledSubscriptions.Owns(prepared),
                    token, (before, after) => confirm(before, after, token));
                if (_closed || _shuttingDown) return;
                settled = receipt.Outcome != ProfileRefreshResult.Declined;
                if (receipt.Outcome == ProfileRefreshResult.Updated)
                {
                    try
                    {
                        _failedRetries.Retire(record);
                        ReportRefreshPresentation(receipt.Subject, receipt.Outcome, receipt.HttpFailure);
                    }
                    catch (Exception)
                    {
                        Toast(L.T("订阅已保存，但刷新状态未能显示。无需重复更新。"), MessageKind.Warning);
                        return;
                    }
                    Toast(automatic ? L.F($"已自动更新 {receipt.Subject.Name}；重新连接后使用新节点。")
                        : L.T("已保存审核通过的订阅；当前连接不变。"), automatic ? MessageKind.Info : MessageKind.Success);
                }
                else if (!automatic) Toast(L.T("本次未替换订阅。"), MessageKind.Info);
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { }
            catch (ProfileEditPhaseFailure error) when (error.Phase == ProfileEditPhase.Persistence)
            {
                _failedRetries.BlockUntilReopen();
                if (!_closed && !_shuttingDown) Toast(L.T("订阅保存结果未能确认，请重新打开 Weave 后再操作。"), MessageKind.Warning);
            }
            catch (Exception)
            { if (!_closed && !_shuttingDown) Toast(L.T("待审核订阅已变化或无法确认，请重新读取后再操作。"), MessageKind.Warning); }
        });
        return settled;
    }

    private async Task<bool> AppliesByItselfAsync(SubscriptionRecord before, SubscriptionRecord after, CancellationToken token)
    {
        var (old, next) = (ProfileReviewInput.Capture(before), ProfileReviewInput.Capture(after));
        var diff = await Task.Run(() => ProfileReviewDiff.Compare(old, next, token), token);
        var chain = ChainToggle.IsOn;
        var namedImpact=NamedGroupProfileImpact.Inspect(_model.NamedGroups?.Groups,diff);
        return namedImpact.SafeUnattended && old.Matches(before) && next.Matches(after) && diff.AppliesByItself(diff.Impact(_model.RoutesInUse,
            (SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Id, (NodeComboBox.SelectedItem as ProxyNode)?.Id ?? _missingFixedNodeId,
            chain ? (ChainSubscription.SelectedItem as SubscriptionRecord)?.Id : null, chain ? (ChainNode.SelectedItem as ProxyNode)?.Id : null));
    }
}
