namespace Weave.Windows.Core;

/// <summary>
/// Owns page-local offsets while the shared UI viewport's restoration is queued.
/// A rapid intermediate visit has not acquired that viewport, so its outgoing
/// offset must not overwrite the page's last observed position.
/// Called only on the owning UI dispatcher; this is not a native scroll-completion observer.
/// </summary>
internal sealed class PageVisitMemory
{
    internal sealed record Visit(string Page, double Offset);

    private readonly Dictionary<string, double> _offsets = new(StringComparer.Ordinal);
    // Pending ownership prevents an inherited/pre-layout viewport from
    // overwriting that page's last correct offset. Abandoning an unmeasured
    // visit disables its callback without granting ownership to that viewport.
    private bool _restorePending;
    private bool _restoreAllowed;
    internal readonly record struct Viewport(double PageHeight, double StackHeight,
        double ExtentHeight, double ViewportHeight, double ScrollableHeight, double VerticalPadding);
    private const double LayoutTolerance = 1; // DIP, only measure/arrange rounding.
    private const double ScrollTolerance = 0.5; // DIP, actual offset acknowledgement.
    internal Visit? Current { get; private set; }

    internal Visit Begin(string from, string to, double outgoingOffset)
    {
        if (!_restorePending && double.IsFinite(outgoingOffset) && outgoingOffset >= 0) _offsets[from] = outgoingOffset;
        var visit = new Visit(to, _offsets.GetValueOrDefault(to));
        Current = visit;
        _restorePending = true;
        _restoreAllowed = true;
        return visit;
    }

    // Returning to an identically named page is a different visit.
    internal bool IsCurrent(Visit? visit) => ReferenceEquals(Current, visit);

    internal bool OwnsRestore(Visit? visit) => visit is not null && IsCurrent(visit) && _restorePending && _restoreAllowed;

    internal void AbandonRestore(Visit visit)
    {
        if (OwnsRestore(visit)) _restoreAllowed = false;
    }

    // A deliberate interaction now owns the live viewport, even if the
    // automatic layout/restore was still queued or abandoned.
    internal void TakeViewportForUser()
    {
        if (Current is null) return;
        _restorePending = false;
        _restoreAllowed = false;
    }

    internal bool TryPlanRestore(Visit visit, Viewport view, out double target)
    {
        target = 0;
        if (!OwnsRestore(visit) || !double.IsFinite(visit.Offset) || visit.Offset < 0 || !IsMeasuredViewport(view)) return false;
        target = Math.Min(visit.Offset, view.ScrollableHeight);
        return true;
    }

    internal static bool IsMeasuredViewport(Viewport view)
    {
        if (!double.IsFinite(view.PageHeight) || view.PageHeight <= 0 ||
            !double.IsFinite(view.StackHeight) || view.StackHeight <= 0 ||
            !double.IsFinite(view.ExtentHeight) || view.ExtentHeight < 0 ||
            !double.IsFinite(view.ViewportHeight) || view.ViewportHeight <= 0 ||
            !double.IsFinite(view.ScrollableHeight) || view.ScrollableHeight < 0 ||
            !double.IsFinite(view.VerticalPadding) || view.VerticalPadding < 0) return false;
        // The one visible page must fit its measured content stack, and the
        // ScrollViewer's actual extent must describe that stack (optionally
        // stretched to the viewport, with its own padding). A preceding
        // shorter page's range is not a valid basis for clamping this visit.
        var span = Math.Max(0, view.ExtentHeight - view.ViewportHeight);
        var extentDelta = Math.Min(Math.Abs(view.ExtentHeight - view.StackHeight),
            Math.Abs(view.ExtentHeight - Math.Max(view.StackHeight, view.ViewportHeight)));
        // PageStack has just one visible direct child. Its arranged height
        // can equal that child or be stretched to the current viewport if
        // the child is genuinely shorter. A coherent but stale taller
        // preceding stack/extent must not authorize this smaller new page.
        var stackDelta = Math.Min(Math.Abs(view.StackHeight - view.PageHeight),
            Math.Abs(view.StackHeight - Math.Max(view.PageHeight, view.ViewportHeight)));
        if (stackDelta > LayoutTolerance ||
            Math.Abs(span - view.ScrollableHeight) > LayoutTolerance ||
            extentDelta > view.VerticalPadding + LayoutTolerance) return false;
        return true;
    }

    internal bool TryCompleteRestore(Visit visit, double target, double observed)
    {
        if (!OwnsRestore(visit) || !double.IsFinite(target) || target < 0 ||
            !double.IsFinite(observed) || observed < 0 || Math.Abs(target - observed) > ScrollTolerance)
            return false;
        Complete(visit);
        return true;
    }

    internal void Complete(Visit visit)
    {
        if (!OwnsRestore(visit)) return;
        _restorePending = false;
        _restoreAllowed = false;
    }
}
