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
            var appList = new ListView { SelectionMode = ListViewSelectionMode.None, MaxHeight = 270, MinWidth = 250,
                HorizontalContentAlignment = HorizontalAlignment.Stretch, Visibility = Visibility.Collapsed };
            var filter = new TextBox { PlaceholderText = L.T("筛选目标、协议或规则"), MaxLength = 128 };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(filter, L.T("筛选活动连接"));
            var appFilter = new TextBox { PlaceholderText = L.T("按应用名称筛选"), MaxLength = 128, Visibility = Visibility.Collapsed };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(appFilter, appFilter.PlaceholderText);
            var showApps = false;
            var closeOne = new Button { Content = L.T("结束选中连接"), IsEnabled = false };
            var controls = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            controls.Children.Add(refresh); controls.Children.Add(closeOne);
            var body = new StackPanel { Spacing = 12 };
            body.Children.Add(tabs); body.Children.Add(filter); body.Children.Add(appFilter); body.Children.Add(controls); body.Children.Add(status); body.Children.Add(list); body.Children.Add(appList);
            var dialog = new ContentDialog { Title = L.T("活动连接"), XamlRoot = RootGrid.XamlRoot,
                RequestedTheme = RootGrid.ActualTheme, Content = body, CloseButtonText = L.T("关闭面板"),
                DefaultButton = ContentDialogButton.Close };
            var busy = false;
            ConnectionSnapshot? current = null;
            var cached = new List<(LiveConnection Model, ListViewItem View)>();
            var appRows = new List<(ActiveAppBytes Model, ListViewItem View)>();
            string? lastTerm = null, lastAppTerm = null;
            string sampleVolume = "";
            void FilterApps()
            {
                if (current is null || !showApps || token.IsCancellationRequested) return;
                string term = appFilter.Text.Trim();
                if (string.Equals(term, lastAppTerm, StringComparison.OrdinalIgnoreCase)) return;
                lastAppTerm = term; appList.Items.Clear();
                string unknown = L.T("未识别应用");
                foreach (var (model, view) in appRows)
                    if (model.MatchesInspectorFilter(term, unknown)) appList.Items.Add(view);
                status.Text = FormatObservedAppSummary(current, sampleVolume, term.Length == 0 ? null : appList.Items.Count);
            }
            appFilter.TextChanged += (_, _) => FilterApps();
            void FilterRows()
            {
                if (current is null || showApps || token.IsCancellationRequested) return;
                string term = filter.Text.Trim();
                if (string.Equals(term, lastTerm, StringComparison.OrdinalIgnoreCase)) return;
                lastTerm = term;
                var selected = list.SelectedItem as ListViewItem;
                list.Items.Clear();
                foreach (var (model, view) in cached)
                    if (model.MatchesInspectorFilter(term)) list.Items.Add(view);
                if (selected is not null && list.Items.Contains(selected)) list.SelectedItem = selected;
                status.Text = FormatInspectorSummary(current, term.Length == 0 ? null : list.Items.Count);
            }
            filter.TextChanged += (_, _) => FilterRows();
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

            async Task ReadPageAsync(bool requestedApps, Guid? endId)
            {
                current = null; lastTerm = lastAppTerm = null; cached.Clear(); appRows.Clear();
                appList.Items.Clear(); list.Items.Clear(); status.Text = L.T("正在读取连接…");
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
                        var details = new StackPanel { Spacing = 2 };
                        details.Children.Add(new TextBlock { Text = string.IsNullOrEmpty(row.Host) ? L.T("未知目标") : row.Host,
                            TextTrimming = TextTrimming.CharacterEllipsis });
                        details.Children.Add(new TextBlock { Text = $"{row.Network}  {row.Rule}     ↓ {FormatCounter(row.Download)}   ↑ {FormatCounter(row.Upload)}",
                            FontSize = 12, Opacity = 0.8, TextTrimming = TextTrimming.CharacterEllipsis });
                        cached.Add((row, new ListViewItem { Content = details, Tag = row.Id, HorizontalContentAlignment = HorizontalAlignment.Stretch }));
                    }
                    current = snapshot;
                    FilterRows();
                }
                catch (OperationCanceledException) when (token.IsCancellationRequested) { }
                catch (Exception error) when (error is IOException or InvalidDataException or InvalidOperationException or HttpRequestException or
                    OperationCanceledException or System.Text.Json.JsonException)
                { if (!token.IsCancellationRequested && requestedApps == showApps) status.Text = L.T("无法读取连接。请确认仍已连接，并使用与客户端配套的服务。"); }
            }
            async Task ReloadAsync(Guid? endId = null)
            {
                if (busy || token.IsCancellationRequested) return;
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
                        await ReadPageAsync(requestedApps, endId);
                        endId = null; // a close action is never replayed for the next view
                    } while (!token.IsCancellationRequested && requestedApps != showApps);
                }
                finally { busy = false; if (!token.IsCancellationRequested) refresh.IsEnabled = true; }
            }
            async Task SwitchAsync(bool toApps)
            {
                if (toApps == showApps || token.IsCancellationRequested) return;
                showApps = toApps;
                filter.Visibility = list.Visibility = closeOne.Visibility = showApps ? Visibility.Collapsed : Visibility.Visible;
                appFilter.Visibility = appList.Visibility = showApps ? Visibility.Visible : Visibility.Collapsed;
                await ReloadAsync();
            }
            tabs.SelectionChanged += async (_, _) =>
            {
                if (tabs.SelectedItem is { } selected) await SwitchAsync(ReferenceEquals(selected, appsTab));
            };
            list.SelectionChanged += (_, _) => closeOne.IsEnabled = !busy && list.SelectedItem is ListViewItem { Tag: Guid };
            refresh.Click += async (_, _) => await ReloadAsync();
            closeOne.Click += async (_, _) => { if (list.SelectedItem is ListViewItem { Tag: Guid id }) await ReloadAsync(id); };
            dialog.Opened += async (_, _) => await ReloadAsync();
            dialog.Closing += (_, _) => life.Cancel();
            await dialog.ShowAsync();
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
            var part = total == 0 ? 0 : (double)(((decimal)app.Download + app.Upload) * 100 / total);
            var tile = new StackPanel { Spacing = 3 };
            tile.Children.Add(new TextBlock { Text = name, TextTrimming = TextTrimming.CharacterEllipsis });
            tile.Children.Add(new TextBlock { Text = L.F($"下载 {FormatCounter(app.Download)}，上传 {FormatCounter(app.Upload)}，{app.Connections} 个连接"),
                TextWrapping = TextWrapping.Wrap, Opacity = 0.82 });
            var bar = new ProgressBar { Minimum = 0, Maximum = 100, Value = part, Height = 3, Margin = new Thickness(0, 2, 0, 4) };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(bar, L.F($"占本次可见代理流量 {Math.Round(part)}%"));
            tile.Children.Add(bar); yield return (app, new ListViewItem { Content = tile, HorizontalContentAlignment = HorizontalAlignment.Stretch });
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

    private static string FormatCounter(long bytes) => bytes < 1024 ? $"{bytes} B" : Volume(bytes);
    private static string Volume(long value) { var (amount, unit) = RateFormat.Total(value); return $"{amount} {unit}"; }
}
