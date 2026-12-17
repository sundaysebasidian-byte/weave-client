using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Input;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _routePreviewOpen;

    private async void ExplainRoute_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || !_dataLoaded || _busy || _routePreviewOpen || RootGrid.XamlRoot is not { } root) return;
        var application = RoutePreviewInput("应用名或完整路径（可选）", 800);
        var destination = RoutePreviewInput("目标域名或 IP", 800);
        var address = RoutePreviewInput("已知道的目标 IP（可选）", 120);
        var dst = RoutePreviewInput("目标端口（可选）", 32);
        var src = RoutePreviewInput("源端口（可选）", 32);
        var protocol = new ComboBox { Header = L.T("网络协议（可选）"),
            HorizontalAlignment = HorizontalAlignment.Stretch, ItemsSource = new[] { L.T("未知"), "TCP", "UDP" }, SelectedIndex = 0 };
        var submit = new Button { Content = L.T("解释分流") };
        var output = new TextBlock { TextWrapping = TextWrapping.Wrap, IsTextSelectionEnabled = false };
        AutomationProperties.SetLiveSetting(output, AutomationLiveSetting.Polite);
        var stack = new StackPanel { Spacing = 10 };
        stack.Children.Add(new TextBlock
        {
            Text = L.T("只根据当前设置预览下一次连接。不访问网络、不解析地址、不修改规则，也不能确认实际流量的走向。"),
            TextWrapping = TextWrapping.Wrap,
        });
        foreach (var field in new Control[] { application, destination, address, dst, src, protocol, submit })
            stack.Children.Add(field);
        stack.Children.Add(output);

        void Report()
        {
            if (_closed || _shuttingDown) return;
            var mode = (RoutingMode)RoutingSelector.SelectedIndex;
            var settings = new RoutePreviewSettings(mode, StunToggle.IsOn, ChinaDirectToggle.IsOn, DomainRulesBox.Text,
                (SubscriptionComboBox.SelectedItem as SubscriptionRecord)?.Id,
                (NodeComboBox.SelectedItem as ProxyNode)?.Id, _missingFixedNodeId is not null,
                ChainToggle.IsOn, (ChainSubscription.SelectedItem as SubscriptionRecord)?.Id,
                (ChainNode.SelectedItem as ProxyNode)?.Id);
            var result = RoutePreview.Explain(new(application.Text, destination.Text, address.Text, dst.Text, src.Text,
                protocol.SelectedIndex switch { 1 => "tcp", 2 => "udp", _ => null }),
                settings, _model.AppRoutes.ToArray(), _model.Subscriptions.ToArray());
            var modeLabel = L.T(mode switch { RoutingMode.Rule => "规则", RoutingMode.Global => "全局",
                RoutingMode.Direct => "直连", _ => "未知" });
            var status = L.T(result.State switch
            {
                RoutePreviewState.Match => "按所填信息匹配",
                RoutePreviewState.Unknown => "暂不能判断",
                _ => "无法完成预览",
            });
            var text = L.F($"所选模式：{modeLabel}") + "\n" + status + " · " + L.T(result.StageKey) + "\n" + L.T(result.DetailKey) +
                (result.TargetKey is { } target ? "\n" + L.F($"配置指向：{L.T(target)}") : "") +
                (result.ConfiguredCandidateKey is { } candidate ? "\n" + L.F($"配置候选：{L.T(candidate)}") : "") +
                (result.EligibilityKey is { } eligibility ? "\n" + L.T(eligibility) : "");
            if (output.Text == text) return;
            output.Text = text;
            if (output.IsLoaded && AutomationPeer.ListenerExists(AutomationEvents.LiveRegionChanged))
            {
                var peer = FrameworkElementAutomationPeer.FromElement(output) ?? FrameworkElementAutomationPeer.CreatePeerForElement(output);
                peer?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);
            }
        }

        void ClearStale() { if (output.Text.Length != 0) output.Text = ""; }
        foreach (var field in new[] { application, destination, address, dst, src })
        {
            field.TextChanged += (_, _) => ClearStale();
            field.KeyDown += (_, args) => SubmitOnEnter(args, Report);
        }
        protocol.SelectionChanged += (_, _) => ClearStale();
        submit.Click += (_, _) => Report();
        var dialog = new ContentDialog
        {
            XamlRoot = root,
            RequestedTheme = RootGrid.ActualTheme,
            Title = L.T("解释分流"),
            Content = new ScrollViewer { MaxHeight = 450, VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Content = stack },
            CloseButtonText = L.T("关闭"),
        };
        _routePreviewOpen = true;
        try { await dialog.ShowAsync(); }
        finally
        {
            _routePreviewOpen = false;
            if (!_closed && !_shuttingDown && RoutesPanel.Visibility == Visibility.Visible)
                ExplainRouteButton.Focus(FocusState.Programmatic);
        }
    }

    private static TextBox RoutePreviewInput(string label, int capacity) => new()
    { Header = L.T(label), MaxLength = capacity, HorizontalAlignment = HorizontalAlignment.Stretch };
}
