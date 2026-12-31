namespace Weave.Windows.Core;

// Pure validation for the owner of the independent encrypted catalog.
// A profile refresh may leave an existing inactive authored group stale;
// never silently remove its references or replace it with global Automatic.
internal static class NamedExitGroupEdits
{
    internal static NamedExitGroup[] Prepare(NamedExitGroupSnapshot current,
        IReadOnlyCollection<NamedExitGroup> desired, IReadOnlyList<SubscriptionRecord> library,
        string? defaultSelection, IEnumerable<RouteTarget> routeTargets)
    {
        var old = NamedExitGroupGraph.Validate(current.Groups);
        var next = NamedExitGroupGraph.Validate(desired);
        // Do not accept a removal that silently changes saved exit identity.
        var selected = NamedExitGroupGraph.SelectedGroup(defaultSelection);
        if (selected is not null && old.ContainsKey(selected) && !next.ContainsKey(selected)) throw InUse();
        foreach (var t in routeTargets)
        {
            if (t.Kind != RouteKind.NamedGroup) continue;
            var id = NamedExitGroupGraph.RouteGroup(t);
            if (old.ContainsKey(id) && !next.ContainsKey(id)) throw InUse();
        }

        // Check edited/new groups against the current actual library, including
        // any nested descendants. An unrelated already-stale group is not
        // silently repaired or forced to be deleted just to edit another.
        foreach (var group in next.Values)
        {
            if (!old.TryGetValue(group.Id, out var prior) ||
                group.Name != prior.Name || group.Strategy != prior.Strategy ||
                group.Selection != prior.Selection || !group.Members.SequenceEqual(prior.Members))
                _ = NamedExitGroupGraph.Resolve(desired, [group.Id], library);
        }
        return desired.Select(g => g with { Members = g.Members.ToArray() }).ToArray();
    }

    private static InvalidDataException InUse() =>
        new(L.T("策略组仍被默认出口或分流规则使用，请先更改引用。"));
}
