using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>Groups of websites with an exit of their own, and names with an address or resolver of their own.</summary>
public sealed partial class MainWindow
{
    private string _nameRules = "";

    private void ToggleServices_Click(object sender, RoutedEventArgs e)
    {
        ServicesSection.IsExpanded = !ServicesSection.IsExpanded;
        if (!ServicesSection.IsExpanded) return;
        RefreshServices();
        RoutesPanel.UpdateLayout();
        ServicesSection.StartBringIntoView(new BringIntoViewOptions { AnimationDesired = PageMotion.AnimationsAllowed });
    }

    private void RefreshServices()
    {
        if (_closed || !_dataLoaded) return;
        ServicesRow.Detail = _model.Services.Count == 0 ? "" : _model.Services.Count.ToString();
        if (!ServicesSection.IsExpanded) return;
        var labels = new RouteTargetLabelCatalog(_model.Subscriptions, _model.NamedGroups?.Groups);
        ServiceList.Children.Clear();
        foreach (var id in ServiceCatalog.Ids)
        {
            var route = _model.Services.FirstOrDefault(item => item.Id == id);
            Add(route, ServiceCatalog.Name(id), () => EditServiceAsync(id, route));
        }
        foreach (var route in _model.Services.Where(item => !item.BuiltIn)) Add(route, route.Name, () => EditServiceAsync(route.Id, route));

        void Add(ServiceRoute? route, string name, Func<Task> edit)
        {
            if (route?.FromList == true) name += " · " + L.F($"{route.Entries.AsSpan().Count('\n') + 1:N0} 条");
            var exit = route is null ? L.T("跟随默认出口") : labels.Resolve(route.Target).Label(L.Language);
            var row = new LinkRow { Icon = "\uE015", Content = name, Detail = exit };
            AutomationProperties.SetName(row, name + "，" + exit);
            row.Click += async (_, _) => await edit();
            ServiceList.Children.Add(row);
        }
    }

    private async void AddService_Click(object sender, RoutedEventArgs e) => await EditServiceAsync(ServiceRoutes.NewId(), null);

    private async void AddRuleList_Click(object sender, RoutedEventArgs e) => await EditServiceAsync(ServiceRoutes.NewId(), null, true);

    private async Task EditServiceAsync(string id, ServiceRoute? route, bool fromList = false)
    {
        fromList |= route?.FromList == true;
        if (_busy || _closed || _shuttingDown || !_dataLoaded || RejectUnavailableLibrary() || RootGrid.XamlRoot is not { } root) return;
        var builtIn = ServiceCatalog.Ids.Contains(id);
        if (!builtIn && route is null && _model.Services.Count(item => !item.BuiltIn) >= ServiceRoutes.MaxCustom)
        { Toast(L.F($"最多添加 {ServiceRoutes.MaxCustom} 个分组。"), MessageKind.Info); return; }

        var profiles = SavedRouteEditor.SubscriptionChoices(_model.Subscriptions.Where(record => record.Nodes.Count > 0));
        // An automatic exit may also pick among the nodes of every subscription.
        var shared = new SavedRouteEditor.Choice<SubscriptionRecord>(new() { Id = RouteTarget.AllSubscriptions, Name = "", Source = "", Payload = "", ProviderYaml = "",
            Nodes = [] }, L.T("全部订阅"));
        var name = new TextBox { Header = L.T("名称"), Text = route?.Name ?? "", MaxLength = 48 };
        var address = new TextBox { Header = L.T("列表链接"), Text = route?.Source ?? "", PlaceholderText = "https://", MaxLength = 8192 };
        var update = new Button { Content = L.T("更新列表"), Style = (Style)Application.Current.Resources["ChipButton"] };
        var listState = new TextBlock { Style = (Style)Application.Current.Resources["CaptionText"], VerticalAlignment = VerticalAlignment.Center, TextWrapping = TextWrapping.Wrap };
        AutomationProperties.SetLiveSetting(listState, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
        var listRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10 };
        listRow.Children.Add(update);
        listRow.Children.Add(listState);
        var entries = new TextBox { Header = L.T("域名或 IP 网段，每行一个"), Text = route?.Entries.Replace("\n", "\r") ?? "", AcceptsReturn = true,
            TextWrapping = TextWrapping.Wrap, Height = 120, PlaceholderText = "example.com" };
        var modes = new List<string> { L.T("自动测速"), L.T("固定节点"), L.T("直连"), L.T("阻止"), L.T("策略组") };
        if (builtIn) modes.Insert(0, L.T("跟随默认出口"));
        var shift = builtIn ? 1 : 0;
        var kinds = new[] { RouteKind.Automatic, RouteKind.FixedNode, RouteKind.Direct, RouteKind.Block, RouteKind.NamedGroup };
        var mode = new ComboBox { Header = L.T("出口"), ItemsSource = modes, HorizontalAlignment = HorizontalAlignment.Stretch,
            SelectedIndex = route is null ? 0 : Array.IndexOf(kinds, route.Target.Kind) + shift };
        var profile = new ComboBox { Header = L.T("订阅"), DisplayMemberPath = "Label", HorizontalAlignment = HorizontalAlignment.Stretch };
        var wanted = route is null ? profiles.FirstOrDefault()?.Value.Id : route.Target.SubscriptionId;
        var node = new ComboBox { Header = L.T("节点"), DisplayMemberPath = "Label", HorizontalAlignment = HorizontalAlignment.Stretch };
        var words = new TextBox { Header = L.T("只用名称含这些词的节点，可不填"), PlaceholderText = L.T("例如：香港, HK"), Text = route?.Target.Words ?? "", MaxLength = 400 };
        var groups = new ComboBox { Header = L.T("策略组"), DisplayMemberPath = "Label", HorizontalAlignment = HorizontalAlignment.Stretch };
        var groupChoices = SavedRouteEditor.GroupChoices(_model.NamedGroups?.Groups ?? []);
        groups.ItemsSource = groupChoices;
        try
        {
            if (route?.Target.Kind == RouteKind.NamedGroup)
                groups.SelectedItem = groupChoices.FirstOrDefault(c => c.Value.Id == NamedExitGroupGraph.RouteGroup(route.Target));
        }
        catch (InvalidDataException) { }
        AutomationProperties.SetAutomationId(groups, "ServiceRouteNamedGroup");
        var problem = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed, Foreground = (Brush)Application.Current.Resources["WeaveDangerBrush"] };
        AutomationProperties.SetLiveSetting(problem, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);

        string? Words(SubscriptionRecord chosen)
        {
            var limit = SubscriptionOptions.NormalizeWords(words.Text) ?? throw new InvalidDataException(L.T("词太多或太长。"));
            if (limit.Length == 0) return null;
            IEnumerable<ProxyNode> nodes = ReferenceEquals(chosen, shared.Value)
                ? profiles.SelectMany(choice => choice.Value.Nodes) : chosen.Nodes;
            return nodes.Any(RouteTarget.Automatic(chosen.Id, limit).Accepts) ? limit : throw new InvalidDataException(L.T("这份订阅里没有名称包含这些词的节点。"));
        }
        RouteKind? Kind() => mode.SelectedIndex < shift ? null : kinds[mode.SelectedIndex - shift];
        var automaticProfiles = profiles.Count > 1 || profiles.Count == 1 && route?.Target.IsShared == true
            ? profiles.Append(shared).ToArray() : profiles;
        SubscriptionRecord? nodeProfile = null;
        void ShowFields()
        {
            var choices = Kind() is RouteKind.Automatic ? automaticProfiles : profiles;
            if (profile.ItemsSource is not IReadOnlyList<SavedRouteEditor.Choice<SubscriptionRecord>> before || before.Count != choices.Count)
            {
                if (profile.SelectedItem is SavedRouteEditor.Choice<SubscriptionRecord> kept) wanted = kept.Value.Id;
                profile.ItemsSource = choices;
                profile.SelectedItem = choices.FirstOrDefault(choice => choice.Value.Id == wanted);
            }
            profile.Visibility = Kind() is RouteKind.Automatic or RouteKind.FixedNode ? Visibility.Visible : Visibility.Collapsed;
            words.Visibility = Kind() is RouteKind.Automatic ? Visibility.Visible : Visibility.Collapsed;
            node.Visibility = Kind() is RouteKind.FixedNode ? Visibility.Visible : Visibility.Collapsed;
            groups.Visibility = Kind() is RouteKind.NamedGroup ? Visibility.Visible : Visibility.Collapsed;
        }
        void ShowNodeChoices()
        {
            if (Kind() != RouteKind.FixedNode) return;
            var selected = (profile.SelectedItem as SavedRouteEditor.Choice<SubscriptionRecord>)?.Value;
            if (ReferenceEquals(nodeProfile, selected)) return;
            nodeProfile = selected;
            var choices = SavedRouteEditor.NodeChoices(selected?.Nodes ?? []);
            var initial = SavedRouteEditor.InitialFixedNode(route?.Target, selected);
            node.ItemsSource = choices;
            node.SelectedItem = choices.FirstOrDefault(choice => ReferenceEquals(choice.Value, initial));
        }
        ShowFields();
        ShowNodeChoices();
        mode.SelectionChanged += (_, _) => { ShowFields(); ShowNodeChoices(); };
        profile.SelectionChanged += (_, _) => ShowNodeChoices();

        var panel = new StackPanel { Spacing = 14, MinWidth = 320 };
        if (!builtIn) panel.Children.Add(name);
        if (fromList) { panel.Children.Add(address); panel.Children.Add(listRow); }
        else if (!builtIn) panel.Children.Add(entries);
        foreach (var field in new FrameworkElement[] { mode, profile, node, words, groups, problem }) panel.Children.Add(field);
        var editor = new ScrollViewer { Content = panel, MaxHeight = 480 };
        var dialog = new ContentDialog { Title = builtIn ? ServiceCatalog.Name(id) : fromList ? L.T(route is null ? "添加规则列表" : "编辑规则列表") : L.T(route is null ? "添加网站分组" : "编辑网站分组"),
            Content = editor, PrimaryButtonText = L.T("保存"), CloseButtonText = L.T("取消"),
            SecondaryButtonText = !builtIn && route is not null ? L.T("删除") : "", DefaultButton = ContentDialogButton.Primary, XamlRoot = root, RequestedTheme = RootGrid.ActualTheme };
        ServiceRoute? next = null;
        using var stop = new CancellationTokenSource();
        dialog.Closed += (_, _) => stop.Cancel();
        var downloaded = (Source: route?.Source ?? "", Entries: route?.Entries ?? "", route?.Updated, Skipped: 0);
        void ShowList()
        {
            listRow.Visibility = downloaded.Entries.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
            listState.Text = L.F($"{downloaded.Entries.AsSpan().Count('\n') + 1:N0} 条") + (downloaded.Skipped > 0 ? " · " + L.F($"{downloaded.Skipped:N0} 条不支持") : "") +
                (downloaded.Updated is { } time ? " · " + time.ToLocalTime().ToString("yyyy-MM-dd HH:mm") : "");
        }
        async Task DownloadAsync()
        {
            (dialog.IsPrimaryButtonEnabled, update.IsEnabled, address.IsEnabled) = (false, false, false);
            problem.Visibility = Visibility.Collapsed;
            try
            {
                var (source, list) = await _model.DownloadListAsync(address.Text, stop.Token);
                downloaded = (source, list.Entries, DateTimeOffset.UtcNow, list.Skipped);
                address.Text = source;
                ShowList();
            }
            finally { (dialog.IsPrimaryButtonEnabled, update.IsEnabled, address.IsEnabled) = (true, true, true); }
        }
        void ShowProblem(Exception error)
        {
            if (stop.IsCancellationRequested) return;
            problem.Text = error is InvalidDataException ? error.Message : L.T("下载失败，请检查链接和网络。");
            problem.Visibility = Visibility.Visible;
            // A button that was off loses the focus to Cancel.
            if (fromList) address.Focus(FocusState.Programmatic);
        }
        ShowList();
        update.Click += async (_, _) =>
        {
            try { await DownloadAsync(); }
            catch (Exception error) when (error is InvalidDataException or HttpRequestException or IOException or OperationCanceledException) { ShowProblem(error); }
        };
        dialog.PrimaryButtonClick += async (_, args) =>
        {
            next = null;
            var deferral = args.GetDeferral();
            try
            {
                if (Kind() is not { } kind) return;
                var chosen = (profile.SelectedItem as SavedRouteEditor.Choice<SubscriptionRecord>)?.Value;
                var target = kind switch
                {
                    RouteKind.Direct => RouteTarget.Direct(), RouteKind.Block => RouteTarget.Block(),
                    RouteKind.NamedGroup when SavedRouteEditor.TryTarget(4, null, null, _model.Subscriptions,
                        out var namedTarget, (groups.SelectedItem as SavedRouteEditor.Choice<NamedExitGroup>)?.Value, _model.NamedGroups?.Groups) => namedTarget,
                    RouteKind.NamedGroup => throw new InvalidDataException(L.T("请选择有效的策略组")),
                    _ when chosen is null => throw new InvalidDataException(L.T("请选择订阅")),
                    RouteKind.Automatic => RouteTarget.Automatic(chosen.Id, Words(chosen)),
                    _ => RouteTarget.Fixed(chosen.Id, (node.SelectedItem as SavedRouteEditor.Choice<ProxyNode>)?.Value.Id ?? throw new InvalidDataException(L.T("请选择节点"))),
                };
                var label = name.Text.Trim();
                if (!builtIn && label.Length == 0) throw new InvalidDataException(L.T("请填写名称"));
                if (fromList)
                {
                    if (downloaded.Entries.Length == 0 || address.Text.Trim() != downloaded.Source)
                    {
                        editor.IsEnabled = false;
                        try { await DownloadAsync(); }
                        finally { editor.IsEnabled = true; }
                    }
                    next = new(id, label, downloaded.Entries, target, downloaded.Source, downloaded.Updated);
                }
                else next = new(id, builtIn ? "" : label, builtIn ? "" : ServiceRoutes.NormalizeEntries(entries.Text), target);
            }
            catch (Exception error) when (error is InvalidDataException or HttpRequestException or IOException or OperationCanceledException)
            {
                args.Cancel = true;
                ShowProblem(error);
            }
            finally { deferral.Complete(); }
        };
        ContentDialogResult result;
        try { result = await dialog.ShowAsync(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { return; }
        if (result == ContentDialogResult.None || _closed || _shuttingDown) return;
        await RunActionAsync(async () =>
        {
            if (result == ContentDialogResult.Primary && next is not null)
            {
                // A list download can outlive the selected subscription or group.
                if (Kind() != next.Target.Kind ||
                    next.Target.Kind == RouteKind.Automatic &&
                    (profile.SelectedItem is not SavedRouteEditor.Choice<SubscriptionRecord> automatic ||
                     automatic.Value.Id != next.Target.SubscriptionId ||
                     !SavedRouteEditor.IsCurrentAutomaticChoice(automatic.Value, profiles, _model.Subscriptions) ||
                     Words(automatic.Value) != next.Target.Words) ||
                    next.Target.Kind is RouteKind.FixedNode or RouteKind.NamedGroup &&
                    (!SavedRouteEditor.TryTarget(next.Target.Kind == RouteKind.NamedGroup ? 4 : 1,
                        (profile.SelectedItem as SavedRouteEditor.Choice<SubscriptionRecord>)?.Value,
                        (node.SelectedItem as SavedRouteEditor.Choice<ProxyNode>)?.Value, _model.Subscriptions, out var currentTarget,
                        (groups.SelectedItem as SavedRouteEditor.Choice<NamedExitGroup>)?.Value, _model.NamedGroups?.Groups) ||
                     !SavedRouteEditor.SameTarget(next.Target, currentTarget)))
                    throw new InvalidDataException(L.T("当前规则已变化，未保存。请重新打开编辑。"));
                await _model.SaveServiceAsync(next);
            }
            else if (route is not null) await _model.RemoveServiceAsync(id);
            else return;
            RefreshServices();
            MarkSettingsDirty();
        });
    }

    private async void EditNameRules_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || _shuttingDown || !_dataLoaded || RootGrid.XamlRoot is not { } root) return;
        var text = new TextBox { Text = _nameRules.Replace("\n", "\r"), AcceptsReturn = true, TextWrapping = TextWrapping.Wrap, Height = 180,
            FontFamily = new FontFamily("Consolas"), PlaceholderText = "nas.home = 192.168.1.10\rcorp.example.com = https://dns.corp.example.com/dns-query" };
        AutomationProperties.SetName(text, L.T("域名解析"));
        var problem = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed, Foreground = (Brush)Application.Current.Resources["WeaveDangerBrush"] };
        var panel = new StackPanel { Spacing = 12, MinWidth = 360 };
        panel.Children.Add(new TextBlock { Text = L.T("每行一条：域名 = IP，或域名 = 加密 DNS 地址。局域网 DNS 写成 udp://IP。"), TextWrapping = TextWrapping.Wrap });
        panel.Children.Add(text);
        panel.Children.Add(problem);
        var dialog = new ContentDialog { Title = L.T("域名解析"), Content = panel, PrimaryButtonText = L.T("保存"), CloseButtonText = L.T("取消"),
            DefaultButton = ContentDialogButton.Primary, XamlRoot = root, RequestedTheme = RootGrid.ActualTheme };
        var accepted = _nameRules;
        dialog.PrimaryButtonClick += (_, args) =>
        {
            var draft = text.Text.Replace("\r\n", "\n").Replace('\r', '\n').Trim();
            try { NameRules.Parse(draft); accepted = draft; }
            catch (InvalidDataException error) { args.Cancel = true; problem.Text = error.Message; problem.Visibility = Visibility.Visible; }
        };
        try { if (await dialog.ShowAsync() != ContentDialogResult.Primary || _closed || _shuttingDown || accepted == _nameRules) return; }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { return; }
        _nameRules = accepted;
        MarkSettingsDirty();
        UpdateNameRulesDetail();
    }

    private void UpdateNameRulesDetail()
    {
        try { NameRulesRow.Detail = NameRules.Parse(_nameRules) is var rules && rules.Hosts.Count + rules.Resolvers.Count is > 0 and var count ? count.ToString() : ""; }
        catch (InvalidDataException) { NameRulesRow.Detail = "!"; }
    }
}
