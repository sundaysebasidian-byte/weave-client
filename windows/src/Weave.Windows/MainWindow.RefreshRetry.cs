using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private readonly ProfileRetryLedger _failedRetries = new();
    private ProfileFailedRetry? _renderedRetryOffer;
    private Button? _renderedRetryButton;
    private string? _renderedRetryLanguage;
    private bool _retrySurfaceQueued;

    // Coalesce publications and update only outside the synchronous vault/UI
    // collection observer. A disabled/stale old control can never fetch.
    private void ScheduleFailedRefreshSurface()
    {
        if (_closed || _retrySurfaceQueued) return;
        _retrySurfaceQueued = true;
        try
        {
            if (!DispatcherQueue.TryEnqueue(() =>
            {
                _retrySurfaceQueued = false;
                if (_closed) return;
                try { RenderFailedRefreshSurface(); }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                {
                    // Any incomplete surface is not an actionable offer.
                    _renderedRetryOffer = null;
                    _renderedRetryButton = null;
                    try { FailedRefreshPanel.Visibility = Visibility.Collapsed; }
                    catch (Exception unavailable) when (unavailable is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
                }
            })) _retrySurfaceQueued = false;
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { _retrySurfaceQueued = false; }
    }

    private void HideFailedRefreshSurface()
    {
        // No target is never interpreted as the whole library.
        _renderedRetryButton = null;
        _renderedRetryOffer = null;
        _renderedRetryLanguage = null;
        if (FailedRefreshActionSlot.Content is not null) FailedRefreshActionSlot.Content = null;
        if (FailedRefreshPanel.Visibility != Visibility.Collapsed) FailedRefreshPanel.Visibility = Visibility.Collapsed;
    }

    private void RenderFailedRefreshSurface()
    {
        bool ready = _dataLoaded && _model.LibraryViewUsable && !_closed;
        // Most operations have no failures. Avoid copying/scanning the entire
        // library or touching the visual tree in that common path.
        if (!ready || _busy || !_failedRetries.HasRecordedFailures)
        { HideFailedRefreshSurface(); return; }
        var current = _model.Subscriptions.ToArray();
        var offered = _failedRetries.Capture(current, ready, running: false);
        if (offered.OfferedCount == 0) { HideFailedRefreshSurface(); return; }
        if (_renderedRetryOffer is { } previous && _renderedRetryButton is not null &&
            ReferenceEquals(FailedRefreshActionSlot.Content, _renderedRetryButton) &&
            FailedRefreshPanel.Visibility == Visibility.Visible && _renderedRetryLanguage == L.Language &&
            _failedRetries.Resolve(previous, current, ready, _busy).Length == offered.OfferedCount &&
            previous.OfferedCount == offered.OfferedCount)
            return; // same exact filtered target set and language; keep focus

        // A NEW button owns one immutable offer. A delayed callback from an
        // earlier button can only be rejected, not acquire a newer target set.
        string action = L.F($"仅重试 {offered.OfferedCount} 份失败订阅");
        var button = new Button
        {
            Style = (Style)Application.Current.Resources["SmallPillButton"],
            Content = action,
            HorizontalAlignment = HorizontalAlignment.Left,
            MinHeight = 32,
        };
        AutomationProperties.SetName(button, action);
        button.Click += async (_, _) =>
        {
            if (_closed || _busy || !_dataLoaded || !_model.LibraryViewUsable ||
                !ReferenceEquals(_renderedRetryButton, button) || !ReferenceEquals(_renderedRetryOffer, offered)) return;
            // Resolve again *inside* the existing operation gate, before
            // starting a generation or any network request.
            await RefreshSubscriptionsAsync([], offered);
        };
        FailedRefreshSummary.Text = L.T("只重试订阅库中已知失败的项（包括搜索中隐藏的订阅）。");
        FailedRefreshActionSlot.Content = button;
        FailedRefreshPanel.Visibility = Visibility.Visible;
        _renderedRetryLanguage = L.Language;
        _renderedRetryButton = button;
        _renderedRetryOffer = offered;
    }
}
