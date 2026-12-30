namespace Weave.Windows.Core;

// View-only: match exactly the process and resolved target label shown on the
// saved row. Do not search provider payloads, paths, credentials or hidden IDs.
internal static class SavedRouteSearch
{
    internal static string Normalize(string? query) => (query ?? "").Trim();

    private static bool MatchesTerm(WindowsAppRoute route, string term) =>
        term.Length == 0 || route.ProcessName?.Contains(term, StringComparison.OrdinalIgnoreCase) == true ||
        route.TargetLabel.Contains(term, StringComparison.OrdinalIgnoreCase);

    internal static WindowsAppRoute[] Filter(IEnumerable<WindowsAppRoute> routes, string? query)
    {
        var term = Normalize(query);
        return routes.Where(route => MatchesTerm(route, term)).ToArray();
    }

    // A deferred view can briefly retain a retired row or a no-longer-matching
    // label. Do not turn clicks on that old presentation into route mutations.
    // Edit retains the existing unique-process rule. Deletion can recover an
    // invalid legacy duplicate only by that exact selected row reference.
    internal static bool CanDelete(WindowsAppRoute row, IEnumerable<WindowsAppRoute> current, string? query) =>
        current.Count(item => ReferenceEquals(item, row)) == 1 &&
        MatchesTerm(row, Normalize(query));

    internal static bool CanAct(WindowsAppRoute row, IEnumerable<WindowsAppRoute> current, string? query) =>
        row.ProcessName is not null && SavedRouteEditor.IsCurrent(row, current) && MatchesTerm(row, Normalize(query));
}
