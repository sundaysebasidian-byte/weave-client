using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _domainRestoreOpen;
    private (string Draft, string Saved, string Language, string Message)? _domainValidation;

    private void DomainRulesBox_TextChanged(object sender, TextChangedEventArgs e) => RefreshDomainDraftSurface();

    private void RefreshDomainDraftSurface()
    {
        if (!_initialized || _closed || _shuttingDown) return;
        var ready = _dataLoaded && _model.LibraryViewUsable;
        var text = DomainRulesBox.Text;
        var dirty = _domainDraft.Differs(text);
        var rule = RoutingSelector.SelectedIndex == (int)RoutingMode.Rule;
        DomainRuleRestoreButton.IsEnabled = ready && dirty && !_busy && !_domainRestoreOpen;
        var status = ready ? L.T(dirty
            ? rule ? "未保存的修改。使用规则模式连接前，请保存或恢复已保存文本。" : "未保存的修改。所选模式不使用这些规则；草稿未生效。"
            : rule ? "当前文本与已保存文本一致。保存不会直接改变运行中的连接。" : "当前文本与已保存文本一致。所选模式不使用这些规则。") : "";
        if (DomainRulesStatus.Text != status) DomainRulesStatus.Text = status;
        DomainRulesStatus.Visibility = status.Length == 0 ? Visibility.Collapsed : Visibility.Visible;

        // An inline validation error is evidence about that exact old text,
        // not a sticky error on the user's newly edited draft or new language.
        if (_domainValidation is { } error &&
            (!ready || error.Draft != text || error.Saved != _domainDraft.Committed || error.Language != L.Language))
            _domainValidation = null;
        var detail = _domainValidation?.Message ?? "";
        if (DomainRulesValidation.Text != detail) DomainRulesValidation.Text = detail;
        DomainRulesValidation.Visibility = detail.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
    }

    private void ShowDomainValidation(string error)
    {
        _domainValidation = (DomainRulesBox.Text, _domainDraft.Committed, L.Language, error);
        RefreshDomainDraftSurface();
    }

    private void QueueDomainEditorFocus(string expectedDraft, string expectedSaved, bool requireRuleMode = false)
    {
        // Navigation itself restores the previous page scroll on its dispatcher
        // callback. Queue this after that, and never steal focus following a
        // later edit, navigation, library hold or close.
        DispatcherQueue.TryEnqueue(() =>
        {
            if (_closed || _shuttingDown || _busy || _page != "2" || !_dataLoaded || !_model.LibraryViewUsable ||
                !DomainRulesExpander.IsExpanded || DomainRulesBox.Text != expectedDraft || _domainDraft.Committed != expectedSaved ||
                requireRuleMode && RoutingSelector.SelectedIndex != (int)RoutingMode.Rule) return;
            DomainRulesBox.StartBringIntoView();
            DomainRulesBox.Focus(FocusState.Programmatic);
        });
    }

    private void OpenDomainEditorForCorrection(bool requireRuleMode)
    {
        if (_closed || _shuttingDown || !_dataLoaded || !_model.LibraryViewUsable) return;
        NavigateTo("2");
        DomainRulesExpander.IsExpanded = true;
        QueueDomainEditorFocus(DomainRulesBox.Text, _domainDraft.Committed, requireRuleMode);
        RefreshDomainDraftSurface();
    }

    private bool RejectUnsavedDomainRules()
    {
        RejectConnectionInput("自订域名规则有未保存的修改。请先在分流页保存或恢复原文，再连接。");
        OpenDomainEditorForCorrection(requireRuleMode: true);
        return false;
    }

    private bool RejectInvalidSavedDomainRules(string error)
    {
        if (_hiddenToTray) ShowFromTray();
        MessageText.Text = error; // the parser already supplied the localized line/validation error
        ShowDomainValidation(error);
        OpenDomainEditorForCorrection(requireRuleMode: true);
        return false;
    }

    private async void RestoreDomainRules_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _busy || _domainRestoreOpen || _page != "2" ||
            !_dataLoaded || !_model.LibraryViewUsable || _domainDraft.CaptureRestore(DomainRulesBox.Text) is not { } capture) return;
        _domainRestoreOpen = true;
        try
        {
            RefreshDomainDraftSurface();
            var dialog = new ContentDialog
            {
                Title = L.T("恢复已保存规则？"),
                Content = L.T("仅放弃当前未保存的修改，恢复本地已保存的原文。不写入文件，不改变运行中的连接。"),
                PrimaryButtonText = L.T("恢复已保存文本"), CloseButtonText = L.T("取消"),
                DefaultButton = ContentDialogButton.Close, XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
            };
            if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
            if (_closed || _shuttingDown || _busy || _page != "2" || !_dataLoaded || !_model.LibraryViewUsable) return;
            var restored = _domainDraft.ResolveRestore(capture, DomainRulesBox.Text);
            if (restored is null)
            {
                MessageText.Text = L.T("规则草稿或已保存文本已变化，未恢复。");
                return;
            }
            // This is draft-only recovery. Do not save, change a connection,
            // or clear unrelated pending applied-configuration changes.
            _domainValidation = null;
            DomainRulesBox.Text = restored;
            MessageText.Text = L.T("已恢复已保存文本。运行中的连接未改变。");
            QueueDomainEditorFocus(restored, capture.Committed);
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            if (!_closed && !_shuttingDown) MessageText.Text = L.T("无法打开恢复确认，请先关闭当前面板。");
        }
        finally
        {
            _domainRestoreOpen = false;
            RefreshDomainDraftSurface();
        }
    }

    private void ValidateRules_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _busy || _domainRestoreOpen || RejectUnavailableLibrary()) return;
        if (!_dataLoaded)
        {
            MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。");
            return;
        }
        var text = DomainRulesBox.Text;
        var changed = _domainDraft.Differs(text);
        try
        {
            // Explicit valid Save still calls the durable writer even when
            // unchanged; do not convert a storage failure into success.
            var count = _domainDraft.ValidateAndSave(text, value => TrySavePreferences(value));
            if (count is null)
            {
                ShowDomainValidation(L.T("规则未保存。编辑器中的文本已保留，可重试或恢复已保存文本。"));
                return;
            }
            _domainValidation = null;
            var selected = (RoutingMode)RoutingSelector.SelectedIndex;
            if (DomainRuleDraft.NeedsReconnect(changed, selected, _model.NetworkOptions.RoutingMode))
                MarkSettingsDirty();
            MessageText.Text = !changed
                ? L.F($"已检查并保存 {count.Value} 条规则。文本未变，无需为此重新连接。")
                : selected != RoutingMode.Rule
                    ? L.F($"已保存 {count.Value} 条规则。所选模式不使用这些规则。")
                    : count == 1 ? L.T("已保存 1 条规则，重新连接后生效") : L.F($"已保存 {count.Value} 条规则，重新连接后生效");
            RefreshDomainDraftSurface();
        }
        catch (InvalidDataException error)
        {
            MessageText.Text = error.Message;
            ShowDomainValidation(error.Message);
            OpenDomainEditorForCorrection(requireRuleMode: false);
        }
    }
}
