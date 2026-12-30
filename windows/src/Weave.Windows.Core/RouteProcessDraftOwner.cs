namespace Weave.Windows.Core;

// Exact UI-dispatcher visit and actual edit generation for a nonpersistent
// process-name draft. Returning to the same route page or changing then
// restoring the same text does not revive prior picker consent or focus.
internal sealed class RouteProcessDraftOwner
{
    private readonly PageVisitMemory.Visit _visit;
    private readonly ulong _revision;
    private readonly string _draft;
    private RouteProcessDraftOwner(PageVisitMemory.Visit visit, ulong revision, string draft) =>
        (_visit, _revision, _draft) = (visit, revision, draft);

    internal static RouteProcessDraftOwner? Capture(PageVisitMemory pages, string page, ulong revision, string draft) =>
        page == "2" && pages.Current is { Page: "2" } visit ? new(visit, revision, draft) : null;

    internal bool Owns(PageVisitMemory pages, string page, ulong revision, string draft, bool live) =>
        live && page == "2" && pages.IsCurrent(_visit) && revision == _revision &&
        string.Equals(draft, _draft, StringComparison.Ordinal);
}
