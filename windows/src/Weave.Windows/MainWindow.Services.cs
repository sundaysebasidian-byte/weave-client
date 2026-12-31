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
        var labels = new RouteTargetLabelCatalog(_model.Subscriptions);
        ServiceList.Children.Clear();
        foreach (var id in ServiceCatalog.Ids)
        {
            var route = _model.Services.FirstOrDefault(item => item.Id == id);
            Add(route, ServiceCatalog.Name(id), () => EditServiceAsync(id, route));
        }
        foreach (var route in _model.Services.Where(item => !item.BuiltIn)) Add(route, route.Name, () => EditServiceAsync(route.Id, route));

        void Add(ServiceRoute? route, string name, Func<Task> edit)
        {
            var exit = route is null ? L.T("跟随默认出口") : labels.Resolve(route.Target).Label(L.Language);
            var row = new LinkRow { Icon = "\uE015", Content = name, Detail = exit };
            AutomationProperties.SetName(row, name + "，" + exit);
            row.Click += async (_, _) => await edit();
            ServiceList.Children.Add(row);
        }
    }

    private async void AddService_Click(object sender, RoutedEventArgs e) => await EditServiceAsync(ServiceRoutes.NewId(), null);

    private async Task EditServiceAsync(string id, ServiceRoute? route)
    {
        if (_busy || _closed || _shuttingDown || !_dataLoaded || RejectUnavailableLibrary() || RootGrid.XamlRoot is not { } root) return;
        var builtIn = ServiceCatalog.Ids.Contains(id);
        if (!builtIn && route is null && _model.Services.Count(item => !item.BuiltIn) >= ServiceRoutes.MaxCustom)
        { Toast(L.F($"最多添加 {ServiceRoutes.MaxCustom} 个分组。"), MessageKind.Info); return; }

        var profiles = SavedRouteEditor.SubscriptionChoices(_model.Subscriptions.Where(record => record.Nodes.Count > 0));
        var name = new TextBox { Header = L.T("名称"), Text = route?.Name ?? "", MaxLength = 48 };
        var entries = new TextBox { Header = L.T("域名或 IP 网段，每行一个"), Text = route?.Entries.Replace("\n", "\r") ?? "", AcceptsReturn = true,
            TextWrapping = TextWrapping.Wrap, Height = 120, PlaceholderText = "example.com" };
        var modes = new List<string> { L.T("自动测速"), L.T("固定节点"), L.T("直连"), L.T("阻止") };
        if (builtIn) modes.Insert(0, L.T("跟随默认出口"));
        var shift = builtIn ? 1 : 0;
        var kinds = new[] { RouteKind.Automatic, RouteKind.FixedNode, RouteKind.Direct, RouteKind.Block };
        var mode = new ComboBox { Header = L.T("出口"), ItemsSource = modes, HorizontalAlignment = HorizontalAlignment.Stretch,
            SelectedIndex = route is null ? 0 : Array.IndexOf(kinds, route.Target.Kind) + shift };
        var profile = new ComboBox { Header = L.T("订阅"), ItemsSource = profiles, DisplayMemberPath = "Label", HorizontalAlignment = HorizontalAlignment.Stretch,
            SelectedItem = profiles.FirstOrDefault(choice => choice.Value.Id == route?.Target.SubscriptionId) ?? (route is null ? profiles.FirstOrDefault() : null) };
        var node = new ComboBox { Header = L.T("节点"), DisplayMemberPath = "Label", HorizontalAlignment = HorizontalAlignment.Stretch };
        var words = new TextBox { Header = L.T("只用名称含这些词的节点，可不填"), PlaceholderText = L.T("例如：香港, HK"), Text = route?.Target.Words ?? "", MaxLength = 400 };
        var problem = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed, Foreground = (Brush)Application.Current.Resources["WeaveDangerBrush"] };
        AutomationProperties.SetLiveSetting(problem, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);

        string? Words(SubscriptionRecord chosen)
        {
            var wanted = SubscriptionOptions.NormalizeWords(words.Text) ?? throw new InvalidDataException(L.T("词太多或太长。"));
            if (wanted.Length == 0) return null;
            return chosen.Nodes.Any(RouteTarget.Automatic(chosen.Id, wanted).Accepts) ? wanted : throw new InvalidDataException(L.T("这份订阅里没有名称包含这些词的节点。"));
        }
        RouteKind? Kind() => mode.SelectedIndex < shift ? null : kinds[mode.SelectedIndex - shift];
        void ShowFields()
        {
            profile.Visibility = Kind() is RouteKind.Automatic or RouteKind.FixedNode ? Visibility.Visible : Visibility.Collapsed;
            words.Visibility = Kind() is RouteKind.Automatic ? Visibility.Visible : Visibility.Collapsed;
            node.Visibility = Kind() is RouteKind.FixedNode ? Visibility.Visible : Visibility.Collapsed;
        }
        void ShowNodeChoices()
        {
            var choices = SavedRouteEditor.NodeChoices((profile.SelectedItem as SavedRouteEditor.Choice<SubscriptionRecord>)?.Value.Nodes ?? []);
            node.ItemsSource = choices;
            node.SelectedItem = choices.FirstOrDefault(choice => choice.Value.Id == route?.Target.NodeId);
        }
        ShowNodeChoices();
        ShowFields();
        mode.SelectionChanged += (_, _) => ShowFields();
        profile.SelectionChanged += (_, _) => ShowNodeChoices();

        var panel = new StackPanel { Spacing = 14, MinWidth = 320 };
        if (!builtIn) { panel.Children.Add(name); panel.Children.Add(entries); }
        foreach (var field in new FrameworkElement[] { mode, profile, node, words, problem }) panel.Children.Add(field);
        var dialog = new ContentDialog { Title = builtIn ? ServiceCatalog.Name(id) : L.T(route is null ? "添加网站分组" : "编辑网站分组"),
            Content = new ScrollViewer { Content = panel, MaxHeight = 480 }, PrimaryButtonText = L.T("保存"), CloseButtonText = L.T("取消"),
            SecondaryButtonText = !builtIn && route is not null ? L.T("删除") : "", DefaultButton = ContentDialogButton.Primary, XamlRoot = root, RequestedTheme = RootGrid.ActualTheme };
        ServiceRoute? next = null;
        dialog.PrimaryButtonClick += (_, args) =>
        {
            next = null;
            try
            {
                if (Kind() is not { } kind) return;
                var chosen = (profile.SelectedItem as SavedRouteEditor.Choice<SubscriptionRecord>)?.Value;
                var target = kind switch
                {
                    RouteKind.Direct => RouteTarget.Direct(), RouteKind.Block => RouteTarget.Block(),
                    _ when chosen is null => throw new InvalidDataException(L.T("请选择订阅")),
                    RouteKind.Automatic => RouteTarget.Automatic(chosen.Id, Words(chosen)),
                    _ => RouteTarget.Fixed(chosen.Id, (node.SelectedItem as SavedRouteEditor.Choice<ProxyNode>)?.Value.Id ?? throw new InvalidDataException(L.T("请选择节点"))),
                };
                var label = name.Text.Trim();
                if (!builtIn && label.Length == 0) throw new InvalidDataException(L.T("请填写名称"));
                next = new(id, builtIn ? "" : label, builtIn ? "" : ServiceRoutes.NormalizeEntries(entries.Text), target);
            }
            catch (InvalidDataException error)
            {
                args.Cancel = true;
                problem.Text = error.Message;
                problem.Visibility = Visibility.Visible;
            }
        };
        ContentDialogResult result;
        try { result = await dialog.ShowAsync(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { return; }
        if (result == ContentDialogResult.None || _closed || _shuttingDown) return;
        await RunActionAsync(async () =>
        {
            if (result == ContentDialogResult.Primary && next is not null) await _model.SaveServiceAsync(next);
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
