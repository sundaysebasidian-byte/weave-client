using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private static readonly TimeSpan ScenePreviewWait = TimeSpan.FromSeconds(3);
    private CancellationTokenSource? _scenePreviewOperation;
    private CancellationTokenRegistration _scenePreviewRetirement;
    private WindowsNetworkScenePreview.Request? _scenePreviewRequest;

    private void NetworkScenePreview_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _page != "3") return;
        if (ScenePreviewPanel.Visibility == Visibility.Visible) { CloseScenePreview(); return; }

        ScenePreviewIntro.Text = L.T("读取 Windows 首选网络的类型，不保存结果，不应用设置。");
        ScenePreviewDns.ItemsSource = new[] {
            L.T("保持当前设置"), L.T("加密 DNS"), L.T("广告过滤"), L.T("家庭过滤") };
        ScenePreviewDirect.Header = L.T("规则模式下国内直连");
        ScenePreviewDirect.ItemsSource = new[] { L.T("保持当前设置"), L.T("开启"), L.T("关闭") };
        ScenePreviewDns.SelectedIndex = ScenePreviewDirect.SelectedIndex = 0;
        ScenePreviewRun.Content = L.T("预览");
        ScenePreviewClose.Content = L.T("关闭预览");
        ScenePreviewPanel.Visibility = Visibility.Visible;
    }

    private void ScenePreviewClose_Click(object sender, RoutedEventArgs e) => CloseScenePreview();

    private void ScenePreviewChoice_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (ScenePreviewPanel?.Visibility == Visibility.Visible) ClearScenePreview();
    }

    // Closing the panel, leaving Settings, or shutting down abandons only this view.
    private void CloseScenePreview()
    {
        ClearScenePreview();
        ScenePreviewPanel.Visibility = Visibility.Collapsed;
    }

    private void ClearScenePreview(string status = "")
    {
        _scenePreviewRequest = null;
        var old = _scenePreviewOperation;
        _scenePreviewOperation = null;
        _scenePreviewRetirement.Dispose();
        _scenePreviewRetirement = default;
        old?.Cancel(); // The async view owns disposal. The worker retains only linked tokens.
        ScenePreviewRun.IsEnabled = true;
        ScenePreviewStatus.Text = status;
    }

    private async void ScenePreviewRun_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _page != "3" || _scenePreviewOperation is not null) return;
        if (!_model.CanPreviewNetworkScene)
        {
            ClearScenePreview(L.T("请先连接代理"));
            return;
        }
        ClearScenePreview();
        DnsProfile? dns = ScenePreviewDns.SelectedIndex switch
        {
            1 => DnsProfile.Privacy, 2 => DnsProfile.AdBlock, 3 => DnsProfile.Family, _ => null
        };
        bool? direct = ScenePreviewDirect.SelectedIndex switch { 1 => true, 2 => false, _ => null };
        using var operation = new CancellationTokenSource();
        var read = _model.StartNetworkScenePreview(dns, direct, operation.Token);
        if (read is null)
        {
            ClearScenePreview(L.T("上一次读取尚未结束，或连接已变化。请稍后再试。"));
            return;
        }
        var request = read.Request;
        _scenePreviewOperation = operation;
        _scenePreviewRequest = request;
        ScenePreviewRun.IsEnabled = false;
        ScenePreviewStatus.Text = L.T("正在读取 Windows 首选网络…");
        _scenePreviewRetirement = request.Lifetime.Register(() => DispatcherQueue.TryEnqueue(() =>
        {
            if (_closed || !ReferenceEquals(_scenePreviewRequest, request)) return;
            ClearScenePreview(L.T("连接或网络已变化。未应用设置。"));
        }));
        using var wait = CancellationTokenSource.CreateLinkedTokenSource(operation.Token, request.Lifetime);
        const string unavailable = "未能确认当前网络类型或连接已变化，未应用设置。";
        try
        {
            var advice = await read.Completion.WaitAsync(ScenePreviewWait, wait.Token);
            if (_closed || _page != "3" || !ReferenceEquals(_scenePreviewRequest, request)) return;
            if (advice is null || !_model.IsNetworkScenePreviewCurrent(request))
            {
                ClearScenePreview(L.T(unavailable));
                return;
            }
            ScenePreviewStatus.Text = DescribeNetworkSceneAdvice(advice);
        }
        catch (TimeoutException)
        {
            if (!_closed && ReferenceEquals(_scenePreviewRequest, request))
                ClearScenePreview(L.T("读取超时。未应用设置。"));
        }
        catch (OperationCanceledException)
        {
            if (!_closed && ReferenceEquals(_scenePreviewRequest, request)) ClearScenePreview(L.T(unavailable));
        }
        catch (Exception)
        {
            // Do not place native error data or identifiers in UI or logs.
            if (!_closed && ReferenceEquals(_scenePreviewRequest, request)) ClearScenePreview(L.T(unavailable));
        }
        finally
        {
            if (ReferenceEquals(_scenePreviewOperation, operation))
            {
                _scenePreviewOperation = null;
                ScenePreviewRun.IsEnabled = true;
            }
        }
    }

    private static string DescribeNetworkSceneAdvice(WindowsNetworkScenePreview.Advice advice)
    {
        var network = advice.Network switch
        {
            WindowsNetworkScenePreview.Category.Wifi => "Wi-Fi",
            WindowsNetworkScenePreview.Category.MeteredWifi => L.T("按流量计费的 Wi-Fi"),
            WindowsNetworkScenePreview.Category.Cellular => L.T("移动网络"),
            _ => ""
        };
        var afterDns = ScenePreviewDnsLabel(advice.Suggested.Dns);
        var beforeDns = ScenePreviewDnsLabel(advice.Current.Dns);
        var direct = advice.RuleMode
            ? $"{L.T(advice.Current.ChinaDirect ? "开启" : "关闭")} → {L.T(advice.Suggested.ChinaDirect ? "开启" : "关闭")}"
            : L.T("不适用于当前模式");
        return $"{L.T("Windows 首选网络")}: {network}\nDNS: {beforeDns} → {afterDns}\n{L.T("规则模式下国内直连")}: {direct}\n\n{L.T("仅预览，未应用。")}";
    }

    private static string ScenePreviewDnsLabel(DnsProfile profile) => L.T(profile switch
    {
        DnsProfile.AdBlock => "广告过滤", DnsProfile.Family => "家庭过滤", DnsProfile.Custom => "自订 DNS", _ => "加密 DNS"
    });
}
