namespace Weave.Windows.Core;

internal enum NodeProbePlanFailure { None, Empty, InvalidCatalog, StaleSelection }

// Capture once, on the UI thread, before scheduling any probes. A new filter,
// list resort, or recycled row cannot expand or replace the in-flight cohort.
internal sealed class NodeProbePlan
{
    private NodeProbePlan(ProxyNode[] nodes, int catalogCount, bool filtered)
    { Nodes = Array.AsReadOnly(nodes); CatalogCount = catalogCount; Filtered = filtered; }

    internal IReadOnlyList<ProxyNode> Nodes { get; }
    internal int CatalogCount { get; }
    internal bool Filtered { get; }

    internal static NodeProbePlan? Create(SubscriptionRecord record, bool filtered,
        IEnumerable<ProxyNode?>? visible, string regionFilter, string query, out NodeProbePlanFailure failure)
    {
        failure = NodeProbePlanFailure.InvalidCatalog;
        var catalog = record.Nodes.ToArray();
        var ids = new HashSet<string>(StringComparer.Ordinal);
        var names = new HashSet<string>(StringComparer.Ordinal);
        var references = new HashSet<ProxyNode>(ReferenceEqualityComparer.Instance);
        if (string.IsNullOrEmpty(record.Id)) return null;
        // Validate the entire loaded provider, including hidden rows. An
        // ambiguous controller identity outside the filter is still unsafe.
        foreach (var node in catalog)
            if (node is null || string.IsNullOrEmpty(node.Id) || string.IsNullOrEmpty(node.RawName) ||
                !ids.Add(node.Id) || !names.Add(node.RawName) || !references.Add(node)) return null;

        failure = NodeProbePlanFailure.Empty;
        if (catalog.Length == 0) return null;
        if (!filtered)
        { failure = NodeProbePlanFailure.None; return new(catalog, catalog.Length, false); }

        failure = NodeProbePlanFailure.StaleSelection;
        if (visible is null) return null;
        var selected = new HashSet<ProxyNode>(ReferenceEqualityComparer.Instance);
        foreach (var node in visible)
            if (node is null || !references.Contains(node) || !selected.Add(node)) return null;
        // A stale table can still contain valid catalog references. Require
        // the exact complete matching roster for the same filter expression
        // as the view, not merely an in-catalog subset.
        var expected = catalog.Where(node => MatchesFilter(node, NodeRegion.Code(node), regionFilter, query)).ToArray();
        if (!selected.SetEquals(expected)) return null;
        failure = NodeProbePlanFailure.Empty;
        if (expected.Length == 0) return null;
        // Catalog order keeps the existing stable ranking tie-break.
        failure = NodeProbePlanFailure.None;
        return new(expected, catalog.Length, true);
    }

    internal static bool MatchesFilter(ProxyNode node, string nodeRegion, string regionFilter, string query) =>
        (regionFilter == "*" || nodeRegion == regionFilter) &&
        (query.Length == 0 || NodeRegion.MatchesSearch(node, nodeRegion, query));

    internal string Describe(string language) =>
        L.Format($"筛选时的 {Nodes.Count} / {CatalogCount} 个节点（范围已锁定）", language);
}
