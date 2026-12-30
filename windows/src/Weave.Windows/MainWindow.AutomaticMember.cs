using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private DiagnosticEvidenceIdentity? _automaticMemberIdentity;
    private CancellationTokenSource? _automaticMemberRead;
    private AutomaticMemberSample? _automaticMemberSample;
    private string? _automaticMemberNotice;

    private void UpdateAutomaticMemberPanel()
    {
        if (AutomaticMemberResult is null || AutomaticMemberHelp is null || ReadAutomaticMemberButton is null || _closed || _shuttingDown) return;
        if (_automaticMemberIdentity is { } identity &&
            !_model.CanReadDefaultAutomaticMember(identity.Bundle, identity.Revision))
        {
            _automaticMemberIdentity = null;
            _automaticMemberSample = null;
            _automaticMemberNotice = "连接已变化，请重新查看自动出口。";
            _automaticMemberRead?.Cancel();
        }
        var text = _automaticMemberSample is { } sample
            ? L.T("读取时默认自动组成员") + (L.Language == "en" ? ": " : "：") + sample.Profile + " / " + sample.Name + " · " + sample.Protocol
            : _automaticMemberNotice is { } key ? L.T(key) : "";
        // A long provider/node label may be visually trimmed; the read time
        // and scope remain separate, wrapped and untrimmed below it.
        var help = _automaticMemberSample is { } observed
            ? L.T("读取时间") + " · " + observed.ReadAt.ToLocalTime().ToString("T", System.Globalization.CultureInfo.GetCultureInfo(L.Language == "en" ? "en-US" : "zh-CN")) +
                "\n" + L.T("这只是本地选择快照，不代表所有流量路径或节点可达。自动选择可能随后改变。")
            : "";
        if (AutomaticMemberResult.Text != text)
        {
            AutomaticMemberResult.Text = text;
            ToolTipService.SetToolTip(AutomaticMemberResult, text.Length == 0 ? null : text);
        }
        var visibility = text.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
        if (AutomaticMemberResult.Visibility != visibility) AutomaticMemberResult.Visibility = visibility;
        if (AutomaticMemberHelp.Text != help) AutomaticMemberHelp.Text = help;
        var helpVisibility = help.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
        if (AutomaticMemberHelp.Visibility != helpVisibility) AutomaticMemberHelp.Visibility = helpVisibility;
        var enabled = _automaticMemberRead is null;
        if (ReadAutomaticMemberButton.IsEnabled != enabled) ReadAutomaticMemberButton.IsEnabled = enabled;
    }

    private async void ReadAutomaticMember_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _automaticMemberRead is not null) return;
        _automaticMemberSample = null;
        var endpoint = _model.ActiveConnection;
        var revision = _model.NetworkRevision;
        if (endpoint is null || !_model.CanReadDefaultAutomaticMember(endpoint, revision))
        {
            _automaticMemberIdentity = null;
            _automaticMemberNotice = "只有已连接的默认自动组可以读取当前成员。";
            UpdateAutomaticMemberPanel();
            return;
        }
        var identity = new DiagnosticEvidenceIdentity(endpoint, revision);
        using var operation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        _automaticMemberIdentity = identity;
        _automaticMemberRead = operation;
        _automaticMemberNotice = "正在读取本地自动组…";
        UpdateAutomaticMemberPanel();
        try
        {
            var sample = await _model.ReadDefaultAutomaticMemberAsync(endpoint, revision, operation.Token);
            if (!_closed && !_shuttingDown && !operation.IsCancellationRequested &&
                ReferenceEquals(identity, _automaticMemberIdentity) && _model.CanReadDefaultAutomaticMember(endpoint, revision))
            {
                _automaticMemberSample = sample;
                _automaticMemberNotice = sample is null ? "无法确认默认自动组成员。旧版服务或核心可能不支持读取；没有进行测速或切换节点。" : null;
            }
        }
        catch (Exception ex) when (ex is IOException or InvalidDataException or HttpRequestException or InvalidOperationException or OperationCanceledException or TimeoutException)
        {
            if (!_closed && !_shuttingDown && !operation.IsCancellationRequested && ReferenceEquals(identity, _automaticMemberIdentity))
                _automaticMemberNotice = "无法确认默认自动组成员。旧版服务或核心可能不支持读取；没有进行测速或切换节点。";
        }
        finally
        {
            if (ReferenceEquals(operation, _automaticMemberRead)) _automaticMemberRead = null;
            if (!_closed && !_shuttingDown) UpdateAutomaticMemberPanel();
        }
    }
}
