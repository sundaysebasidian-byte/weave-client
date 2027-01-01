using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private sealed record PreparedConnection(SubscriptionRecord? Subscription, ProxyNode? Node, string? NamedGroupId, NamedExitGroupSnapshot? NamedSnapshot,
        SubscriptionRecord? EntrySubscription, ProxyNode? EntryNode, WindowsNetworkOptions Options,
        Preferences Preference, string DomainDraft, SubscriptionRecord[] Library, WindowsAppRoute[] Routes, IReadOnlyList<ServiceRoute> Services);

    private bool RejectConnectionInput(string message)
    {
        // Tray actions must surface local corrections without interrupting a
        // still-working connection. A valid hidden connect stays hidden.
        if (_hiddenToTray) ShowFromTray();
        MessageText.Text = L.T(message);
        return false;
    }

    private bool TryPrepareConnection(out PreparedConnection? prepared)
    {
        prepared = null;
        if (!_dataLoaded)
            return RejectConnectionInput("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。");
        if (!_model.LibraryViewUsable && _hiddenToTray) ShowFromTray();
        if (RejectUnavailableLibrary()) return false;
        if (RoutingSelector.SelectedIndex is < 0 or > 2)
            return RejectConnectionInput("路由模式无效，请重新选择");
        var mode = (RoutingMode)RoutingSelector.SelectedIndex;
        if (mode == RoutingMode.Rule && _domainDraft.Differs(DomainRulesBox.Text))
            return RejectUnsavedDomainRules();

        var namedId=mode==RoutingMode.Direct ? null : _namedDefaultId;
        var namedSnapshot=_model.NamedGroups;
        if(namedId is not null && namedSnapshot is null) return RejectConnectionInput("策略组存储无法验证，未覆盖原数据。");
        var subscription = namedId is null ? SubscriptionComboBox.SelectedItem as SubscriptionRecord : null;
        var node = namedId is null ? NodeComboBox.SelectedItem as ProxyNode : null;
        if (mode != RoutingMode.Direct && _namedDefaultId is null && _missingFixedNodeId is not null)
            return RejectConnectionInput("原固定节点已移除，请重新选择；不会自动切换出口");
        if (mode != RoutingMode.Direct && namedId is null && subscription is null)
        {
            if (_hiddenToTray) ShowFromTray();
            NavigateTo("1"); SetImportOpen(true);
            MessageText.Text = L.T("请先导入并选择订阅");
            return false;
        }
        // Reuse the active-custom-DNS field focus and original draft policy.
        if (!ValidateDnsBeforeConnection()) return false;

        IReadOnlyList<DomainRoute> domainRules = Array.Empty<DomainRoute>();
        if (mode == RoutingMode.Rule)
        {
            try { domainRules = DomainRoute.Parse(_domainDraft.Committed); }
            catch (InvalidDataException error) { return RejectInvalidSavedDomainRules(error.Message); }
        }

        var preferences = ReadPreferenceControls();
        var library = _model.Subscriptions.ToArray();
        var routes = _model.AppRoutes.ToArray();
        var entry = ChainSubscription.SelectedItem as SubscriptionRecord;
        var entryNode = ChainNode.SelectedItem as ProxyNode;
        bool chain = preferences.Chain && mode != RoutingMode.Direct;
        WindowsNetworkOptions options;
        try
        {
            options = new WindowsNetworkOptions
            {
                Services = mode == RoutingMode.Rule ? _model.Services : [], NameRulesText = preferences.NameRules,
                Ipv6Enabled = preferences.Ipv6, EnableTun = preferences.Tun, UseSystemProxy = preferences.UseSystemProxy, ChinaDirect = preferences.ChinaDirect,
                GeoDataDirectory = Path.Combine(AppContext.BaseDirectory, "geodata"),
                DomainRules = domainRules,
                ChainEntrySubscriptionId = chain ? entry?.Id ?? throw new InvalidDataException(L.T("请选择入口订阅")) : null,
                ChainEntryNodeId = chain ? entryNode?.Id ?? throw new InvalidDataException(L.T("请选择入口节点")) : null,
                RoutingMode = mode, BlockUdpStun = preferences.Stun, CustomDnsEndpoint = preferences.CustomDns,
                DnsProfile = (DnsProfile)Math.Max(0, preferences.Dns), AutomaticStrategy = (AutomaticStrategy)preferences.Strategy,
                DnsBootstrap = preferences.Bootstrap, CustomBootstrapDns = preferences.Bootstrap == DnsBootstrapProfile.Custom ? preferences.BootstrapEndpoint : null,
                NamedGroups = namedSnapshot?.Groups ?? [],
                DefaultGroupNodeIds = !chain && mode != RoutingMode.Direct && node is null && namedId is null
                    ? DefaultNodeSubset.ForProfile(preferences.DefaultNodeGroups, subscription?.Id) : [],
            };
            ConnectionInputPreflight.Validate(library, routes, subscription, node, entry, entryNode, chain, options,namedId);
        }
        catch (InvalidDataException error)
        {
            // Core validators already supply localized feedback. Do not
            // double-translate the rendered text or expose config contents.
            if (_hiddenToTray) ShowFromTray();
            MessageText.Text = error.Message;
            return false;
        }

        // Saving desired preferences is part of the explicit connection
        // request. A local save failure must not tear down the current core.
        if (!TrySavePreferences())
        {
            if (_hiddenToTray) ShowFromTray();
            return false;
        }
        prepared = new(subscription, node, namedId,namedSnapshot,entry, entryNode, options, preferences, DomainRulesBox.Text, library, routes, _model.Services);
        return true;
    }

    private bool PreparedStillCurrent(PreparedConnection plan) =>
        !_closed && _dataLoaded && _model.LibraryViewUsable &&
        plan.Preference == ReadPreferenceControls() && plan.DomainDraft == DomainRulesBox.Text &&
        ReferenceEquals(plan.NamedSnapshot,_model.NamedGroups) &&
        ReferenceEquals(plan.Subscription, SubscriptionComboBox.SelectedItem) &&
        ReferenceEquals(plan.Node, NodeComboBox.SelectedItem) &&
        ReferenceEquals(plan.EntrySubscription, ChainSubscription.SelectedItem) &&
        ReferenceEquals(plan.EntryNode, ChainNode.SelectedItem) &&
        plan.Library.SequenceEqual(_model.Subscriptions, ReferenceEqualityComparer.Instance) &&
        plan.Routes.SequenceEqual(_model.AppRoutes, ReferenceEqualityComparer.Instance) && ReferenceEquals(plan.Services, _model.Services);

    // The old session must complete its existing safe stop/recovery. This
    // owner cancels only the subsequent start; it never interrupts cleanup.
    private CancellationTokenSource? _reconnectStopCancellation;
    private string? ReconnectStopStatus => _reconnectStopCancellation is { } stop
        ? L.T(stop.IsCancellationRequested ? "已取消重连，等待停止完成" : "正在停止旧连接") : null;
    private string? ReconnectStopAction => _reconnectStopCancellation is { } stop
        ? L.T(stop.IsCancellationRequested ? "等待停止完成" : "取消重新连接") : null;

    private bool TryCancelReconnectStop()
    {
        if (_reconnectStopCancellation is not { } stop) return false;
        if (!stop.IsCancellationRequested)
        {
            stop.Cancel();
            if (!_closed && !_shuttingDown) UpdateStatus();
        }
        return true;
    }

    private bool StopIntentRetired(CancellationTokenSource stop, bool stopped)
    {
        if (_closed || _shuttingDown) return true;
        if (!stop.IsCancellationRequested) return false;
        Toast(L.T(stopped ? "已取消重新连接；旧连接已停止，未启动新的连接。" : "已取消重新连接。"), MessageKind.Warning);
        return true;
    }

    private Task ConnectTransitionAsync(bool reconnect) => RunActionAsync(async () =>
    {
        // One busy owner from local input validation through a possible stop
        // and subsequent start. No known bad draft can disconnect a live core.
        if (!TryPrepareConnection(out var plan) || plan is null) return;
        if (reconnect)
        {
            using var stop = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
            _reconnectStopCancellation = stop;
            try
            {
                UpdateStatus();
                if (StopIntentRetired(stop, stopped: false)) return;
                // Intentionally no token: cancellation must never interrupt
                // safe core shutdown, proxy recovery or owned-file cleanup.
                await _model.DisconnectAsync();
                if (_closed || _shuttingDown) return;
                // A failed/uncertain stop takes priority over cancellation
                // feedback. Exceptions still reach the existing action guard.
                if (_model.IsConnected)
                {
                    RejectConnectionInput("核心停止尚未确认，请检查服务状态");
                    return;
                }
                if (StopIntentRetired(stop, stopped: true)) return;
                // Revalidate changed input only if the user still wants a
                // replacement connection. A canceled intent never resaves it.
                if (!PreparedStillCurrent(plan) && (!TryPrepareConnection(out plan) || plan is null)) return;
                if (StopIntentRetired(stop, stopped: true)) return;
            }
            finally { _reconnectStopCancellation = null; }
        }
        if (!_closed && !_shuttingDown) await ConnectPreparedAsync(plan);
    });

    private async Task ConnectPreparedAsync(PreparedConnection plan)
    {
        using var connection = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        connection.CancelAfter(TimeSpan.FromSeconds(60));
        if (!_retryAttempt) { CancelRetry(); _retry.Reset(); }
        _connectFailure = null;
        var started = System.Diagnostics.Stopwatch.GetTimestamp();
        _pendingDashboardExit = plan.NamedGroupId is { } groupId
            ? DashboardExitSelection.Named(plan.Options.EnableTun,plan.Options.UseSystemProxy,groupId,plan.Options.NamedGroups,plan.Library)
            : DashboardExitSelection.Capture(plan.Options.RoutingMode, plan.Options.EnableTun,
                plan.Library, plan.Subscription?.Id, plan.Node?.Id) with { UsesSystemProxy = plan.Options.UseSystemProxy, SubsetMemberIds = plan.Options.DefaultGroupNodeIds.ToArray() };
        _connectCancellation = connection;
        ConnectButton.IsEnabled = true;
        UpdateStatus();
        try
        {
            _model.NetworkOptions = plan.Options;
            await _model.ConnectAsync(plan.Options.RoutingMode == RoutingMode.Direct ? "" : plan.NamedGroupId is { } id ? NamedExitGroupGraph.SelectionId(id) : plan.Subscription?.Id ?? "",
                plan.Options.RoutingMode == RoutingMode.Direct ? null : plan.Node?.Id, connection.Token);
            if (_closed) return;
            // The successful session used this plan. A newer visible draft is
            // still pending, not silently marked as applied.
            _settingsDirty = !PreparedStillCurrent(plan);
            // The home headline/inline detail already describes the actual
            // connection. Do not place the long health notice over its exit or
            // disconnect controls. Other pages keep concise action feedback.
            MessageText.Text = "";
            if (ConnectPage.Visibility != Microsoft.UI.Xaml.Visibility.Visible && _model.Health != ConnectionHealthState.Reachable)
                Toast(L.T("连接检测未确认；可在首页查看详情。"), MessageKind.Warning);
            if (_model.ConnectionNotice is { } notice) Toast(notice, MessageKind.Warning);
            UpdateStatus();
            _retry.Connected();
        }
        catch (Exception error)
        {
            _connectFailure = error;
            _connectTimedOut = System.Diagnostics.Stopwatch.GetElapsedTime(started) >= TimeSpan.FromSeconds(59);
            throw;
        }
        finally { _pendingDashboardExit = null; _connectCancellation = null; }
    }
}
