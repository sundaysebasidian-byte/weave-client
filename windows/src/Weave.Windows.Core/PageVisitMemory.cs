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
    private bool _restorePending;
    internal Visit? Current { get; private set; }

    internal Visit Begin(string from, string to, double outgoingOffset)
    {
        if (!_restorePending) _offsets[from] = outgoingOffset;
        var visit = new Visit(to, _offsets.GetValueOrDefault(to));
        Current = visit;
        _restorePending = true;
        return visit;
    }

    // Returning to an identically named page is a different visit.
    internal bool IsCurrent(Visit? visit) => ReferenceEquals(Current, visit);

    internal void Complete(Visit visit)
    {
        if (IsCurrent(visit)) _restorePending = false;
    }
}
