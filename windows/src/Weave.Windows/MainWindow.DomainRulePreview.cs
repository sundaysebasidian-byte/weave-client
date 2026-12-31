using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _domainPreviewOpen;

    private async void PreviewDomainRules_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _hiddenToTray || _minimized || _busy ||
            _domainRestoreOpen || _domainPreviewOpen || _page != "2" || !_dataLoaded ||
            !_model.LibraryViewUsable || !DomainRulesExpander.IsExpanded) return;
        var visit = _pageVisits.Current;
        var revision = _domainEditorRevision;
        var draft = DomainRulesBox.Text;
        _domainPreviewOpen = true;
        try
        {
            RefreshDomainDraftSurface();
            var caption = new TextBlock
            {
                Text = L.T("仅分析打开时的自订草稿（进程路径规则优先）。不保存、不查询 DNS、不连接网络，也不预测实际出口；其他应用规则和所选模式不在此预览范围内。IPv4 映射的 IPv6 地址按 IPv4 匹配。"),
                TextWrapping = TextWrapping.Wrap,
            };
            var host = new TextBox { Header = L.T("域名或 IP"), PlaceholderText = "example.com", MaxLength = 253 };
            var address = new TextBox { Header = L.T("已知目标 IP（可选）"), PlaceholderText = "192.0.2.1", MaxLength = 64 };
            var process = new TextBox { Header = L.T("进程完整路径（可选）"), PlaceholderText = @"C:\Apps\example.exe", MaxLength = 260 };
            var network = new TextBox { Header = L.T("网络类型（可选）"), PlaceholderText = "TCP / UDP", MaxLength = 3 };
            var source = new TextBox { Header = L.T("源端口（可选）"), PlaceholderText = "54321", MaxLength = 5 };
            var destination = new TextBox { Header = L.T("目标端口（可选）"), PlaceholderText = "443", MaxLength = 5 };
            var ports = new Grid { ColumnSpacing = 8 };
            ports.ColumnDefinitions.Add(new ColumnDefinition());
            ports.ColumnDefinitions.Add(new ColumnDefinition());
            Grid.SetColumn(destination, 1); ports.Children.Add(source); ports.Children.Add(destination);
            var optional = new StackPanel { Spacing = 8 };
            optional.Children.Add(address); optional.Children.Add(process); optional.Children.Add(network); optional.Children.Add(ports);
            var details = new Expander
            {
                Header = L.T("补充匹配条件"), Content = optional, HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
            };
            var button = new Button { Content = L.T("检查匹配"), HorizontalAlignment = HorizontalAlignment.Left };
            var result = new TextBlock { TextWrapping = TextWrapping.Wrap };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(result, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
            var panel = new StackPanel { Spacing = 12 };
            panel.Children.Add(caption); panel.Children.Add(host); panel.Children.Add(details); panel.Children.Add(button); panel.Children.Add(result);
            var scroll = new ScrollViewer { Content = panel, MaxHeight = 420, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
            DomainRulePreview? plan = null;
            try { plan = DomainRulePreview.Parse(draft); }
            catch (InvalidDataException error) { result.Text = error.Message; button.IsEnabled = false; }
            void Preview()
            {
                if (_closed || _shuttingDown || _hiddenToTray || _minimized || !_pageVisits.IsCurrent(visit) ||
                    _page != "2" || !_dataLoaded || !_model.LibraryViewUsable ||
                    !DomainRulesExpander.IsExpanded || _domainEditorRevision != revision || DomainRulesBox.Text != draft)
                {
                    result.Text = L.T("规则草稿或页面已变化。请关闭此窗口并重新预览。"); return;
                }
                if (plan is null) return;
                try
                {
                    var evaluation = plan.Evaluate(new(host.Text, address.Text, process.Text, network.Text, source.Text, destination.Text));
                    result.Text = DescribeDomainRulePreview(evaluation);
                }
                catch (InvalidDataException error) { result.Text = error.Message; }
            }
            button.Click += (_, _) => Preview();
            foreach (var box in new[] { host, address, process, network, source, destination })
                box.TextChanged += (_, _) =>
                {
                    if (plan is not null) result.Text = L.T("输入已修改，请重新检查。");
                };
            if (plan is not null) result.Text = L.T("输入已知条件，检查第一条可能匹配的自订规则。");
            var dialog = new ContentDialog
            {
                Title = L.T("离线匹配预览"), Content = scroll,
                CloseButtonText = L.T("关闭面板"), DefaultButton = ContentDialogButton.Close,
                XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
            };
            await dialog.ShowAsync();
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            if (!_closed && !_shuttingDown) Toast(L.T("无法打开规则预览，请先关闭当前面板。"));
        }
        finally
        {
            _domainPreviewOpen = false;
            RefreshDomainDraftSurface();
        }
    }

    private static string DescribeDomainRulePreview(DomainRulePreview.Result value)
    {
        static string Line(DomainRoute.Located x) => L.F($"第 {x.Line} 行：{x.Rule.Kind},{x.Rule.Value},{x.Rule.Target}");
        if (value.Outcome == DomainRulePreview.Outcome.NoInput) return L.T("请至少填写一项已知匹配条件。");
        if (value.Outcome == DomainRulePreview.Outcome.NoMatch) return L.T("已知条件下，没有自订规则匹配。实际出口仍取决于其他规则和模式。");
        if (value.Outcome == DomainRulePreview.Outcome.Match && value.First is { } exact)
            return L.T("第一条匹配的自订规则：") + "\n" + Line(exact);
        var reason = value.Missing switch
        {
            DomainRulePreview.Missing.Host => L.T("缺少域名"),
            DomainRulePreview.Missing.Address => L.T("缺少已知目标 IP（预览不会解析域名）"),
            DomainRulePreview.Missing.Process => L.T("缺少进程完整路径"),
            DomainRulePreview.Missing.Network => L.T("缺少 TCP / UDP 类型"),
            DomainRulePreview.Missing.SourcePort => L.T("缺少源端口"),
            DomainRulePreview.Missing.DestinationPort => L.T("缺少目标端口"),
            DomainRulePreview.Missing.UnicodeRule => L.T("此非 ASCII 域名规则无法在标准化 ASCII 预览中确定匹配"),
            DomainRulePreview.Missing.UnicodeProcessComparison => L.T("非 ASCII 路径的大小写比较在预览中无法确定"),
            _ => L.T("缺少匹配条件")
        };
        var text = L.F($"第一条可能匹配的自订规则（{reason}）：") + "\n" + Line(value.First!.Value);
        if (value.LaterMatch is { } later) text += "\n\n" + L.T("后续已知匹配（若前面的规则均不匹配）：") + "\n" + Line(later);
        return text;
    }
}
