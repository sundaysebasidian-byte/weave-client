using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _domainRestoreOpen;
    private ulong _domainEditorRevision;
    private (string Draft, string Saved, string Language, string Message)? _domainValidation;

    private void DomainRulesBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        _domainEditorRevision = unchecked(_domainEditorRevision + 1);
        RefreshDomainDraftSurface();
    }

    private void RefreshDomainDraftSurface()
    {
        if (!_initialized || _closed || _shuttingDown) return;
        var ready = _dataLoaded && _model.LibraryViewUsable;
        var text = DomainRulesBox.Text;
        var dirty = _domainDraft.Differs(text);
        var rule = RoutingSelector.SelectedIndex == (int)RoutingMode.Rule;
        DomainRuleRestoreButton.IsEnabled = ready && dirty && !_busy && !_domainRestoreOpen && !_domainPreviewOpen;
        DomainRulePreviewButton.IsEnabled = ready && !_busy && !_domainRestoreOpen && !_domainPreviewOpen;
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

    private sealed record DomainEditorReveal(PageVisitMemory.Visit? Visit, int Mode, string Draft, string Saved, string Message)
    {
        internal bool FocusAttempted { get; set; }
        internal bool FocusAcquired { get; set; }
    }
    private DomainEditorReveal? _domainEditorReveal;

    private bool OwnsDomainEditorReveal(DomainEditorReveal reveal) =>
        ReferenceEquals(_domainEditorReveal, reveal) && !_closed && !_shuttingDown && !_hiddenToTray && !_minimized && !_busy &&
        _page == "2" && reveal.Visit is not null && _pageVisits.IsCurrent(reveal.Visit) && _dataLoaded && _model.LibraryViewUsable &&
        DomainRulesExpander.IsExpanded && RoutingSelector.SelectedIndex == reveal.Mode &&
        DomainRulesBox.Text == reveal.Draft && _domainDraft.Committed == reveal.Saved &&
        MessageText.Text == reveal.Message;

    private void RetireDomainRevealIfInputChanged()
    {
        if (_domainEditorReveal is { } reveal &&
            (DomainRulesBox.Text != reveal.Draft || RoutingSelector.SelectedIndex != reveal.Mode))
            _domainEditorReveal = null;
    }

    private void DomainEditorGotFocus()
    {
        if (_domainEditorReveal is { FocusAttempted: true } reveal && OwnsDomainEditorReveal(reveal) &&
            DomainRulesBox.FocusState != FocusState.Unfocused) reveal.FocusAcquired = true;
    }

    private void DomainEditorLostFocus()
    {
        if (_domainEditorReveal is { FocusAcquired: true } && DomainRulesBox.FocusState == FocusState.Unfocused)
            _domainEditorReveal = null;
    }

    private void QueueDomainEditorFocus(string expectedDraft, string expectedSaved, bool requireRuleMode = false)
    {
        _domainEditorReveal = null;
        if (requireRuleMode && RoutingSelector.SelectedIndex != (int)RoutingMode.Rule) return;
        var reveal = new DomainEditorReveal(_pageVisits.Current, RoutingSelector.SelectedIndex,
            expectedDraft, expectedSaved, MessageText.Text);
        _domainEditorReveal = reveal;
        DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            if (!OwnsDomainEditorReveal(reveal)) return;
            RootGrid.UpdateLayout();
            if (!OwnsDomainEditorReveal(reveal)) return;
            // Correction is an explicit action on this visit, not the old
            // remembered position. Retire competing pending page restoration
            // before giving the editor actual focus and a measured reveal.
            if (DomainPageLayoutCoherent()) ReleasePageRestoreForUser();
            else AbandonPageRestore();
            if (!OwnsDomainEditorReveal(reveal)) return;
            var autoBring = ContentScroll.BringIntoViewOnFocusChange;
            bool focusAccepted;
            try
            {
                ContentScroll.BringIntoViewOnFocusChange = false;
                reveal.FocusAttempted = true;
                focusAccepted = DomainRulesBox.Focus(FocusState.Programmatic);
                if (focusAccepted && OwnsDomainEditorReveal(reveal) && DomainRulesBox.FocusState != FocusState.Unfocused)
                    reveal.FocusAcquired = true;
            }
            finally { ContentScroll.BringIntoViewOnFocusChange = autoBring; }
            if (!OwnsDomainEditorReveal(reveal)) return;
            RootGrid.UpdateLayout();
            if (!OwnsDomainEditorReveal(reveal)) return;
            if (TryMeasureDomainReveal(out var target, out _, out _))
                ContentScroll.ChangeView(null, target, null, !PageMotion.AnimationsAllowed);
            else
                DomainRulesBox.StartBringIntoView(new BringIntoViewOptions
                {
                    VerticalAlignmentRatio = 0.35,
                    AnimationDesired = PageMotion.AnimationsAllowed,
                });
            if (!focusAccepted && ReferenceEquals(_domainEditorReveal, reveal)) _domainEditorReveal = null;
        });
    }

    private bool DomainPageLayoutCoherent() =>
        ContentScroll.IsLoaded && PageStack.IsLoaded && RoutesPanel.IsLoaded && RoutesPanel.Visibility == Visibility.Visible &&
        ReferenceEquals(ContentScroll.Content, PageStack) && double.IsFinite(ContentScroll.ZoomFactor) &&
        Math.Abs(ContentScroll.ZoomFactor - 1) <= 0.001 &&
        PageVisitMemory.IsMeasuredViewport(new PageVisitMemory.Viewport(RoutesPanel.ActualHeight, PageStack.ActualHeight,
            ContentScroll.ExtentHeight, ContentScroll.ViewportHeight, ContentScroll.ScrollableHeight,
            ContentScroll.Padding.Top + ContentScroll.Padding.Bottom));

    private bool TryMeasureDomainReveal(out double target, out double above, out double below)
    {
        target = above = below = 0;
        return DomainPageLayoutCoherent() &&
            TryMeasureEditorReveal(DomainRulesBox, MessageBar.Visibility == Visibility.Visible &&
                MessageBar.Opacity > 0 && MessageBar.IsHitTestVisible, out target, out above, out below);
    }

    private void DomainRulesBox_BringIntoViewRequested(UIElement sender, BringIntoViewRequestedEventArgs args)
    {
        if (_domainEditorReveal is not { } reveal || !OwnsDomainEditorReveal(reveal) ||
            !IsEditorDescendant(DomainRulesBox, args.OriginalSource as DependencyObject) ||
            !IsEditorDescendant(DomainRulesBox, args.TargetElement) ||
            !TryMeasureDomainReveal(out _, out var above, out var below)) return;
        args.TargetElement = DomainRulesBox;
        args.TargetRect = new global::Windows.Foundation.Rect(0, -above,
            DomainRulesBox.ActualWidth, DomainRulesBox.ActualHeight + above + below);
        args.AnimationDesired = PageMotion.AnimationsAllowed;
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
        if (_closed || _shuttingDown || _busy || _domainRestoreOpen || _domainPreviewOpen || _page != "2" ||
            !_dataLoaded || !_model.LibraryViewUsable || _domainDraft.CaptureRestore(DomainRulesBox.Text) is not { } capture) return;
        var visit = _pageVisits.Current;
        var revision = _domainEditorRevision;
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
            if (_closed || _shuttingDown || _hiddenToTray || _minimized || _busy || _page != "2" ||
                !_pageVisits.IsCurrent(visit) || !DomainRulesExpander.IsExpanded || !_dataLoaded || !_model.LibraryViewUsable) return;
            // The confirmation covers exactly the old editor generation, not
            // another visit or a changed-then-restored string in the same page.
            var restored = _domainEditorRevision == revision ? _domainDraft.ResolveRestore(capture, DomainRulesBox.Text) : null;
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
        if (_closed || _shuttingDown || _busy || _domainRestoreOpen || _domainPreviewOpen || RejectUnavailableLibrary()) return;
        if (!_dataLoaded)
        {
            MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。");
            return;
        }
        var text = DomainRulesBox.Text;
        if (ClashRuleText.Convert(text) is { } converted)
        {
            // Shown first: which rules were left out, and what they now do, is for the user to check.
            DomainRulesBox.Text = converted.Text.Replace('\n', '\r');
            ShowDomainValidation(L.F($"已转换 Clash 规则：保留 {converted.Kept} 条，跳过 {converted.Skipped} 条不支持的。核对后再点保存。"));
            return;
        }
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
