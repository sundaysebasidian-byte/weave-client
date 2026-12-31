namespace Weave.Windows.Core;

// A named group is a durable reference, not an automatic filter. Member
// identity and exact transport changes must be reviewed, never treated as
// unrelated subscription refresh/undo.
internal readonly record struct NamedGroupProfileImpact(int Removed, int Modified, int Groups, bool Verified)
{
    internal bool SafeUnattended => Verified && Removed==0 && Modified==0;
    internal static IReadOnlySet<string> Nodes(IEnumerable<NamedExitGroup> groups, string profile) =>
        groups.SelectMany(g=>g.Members)
            .Where(m=>m.Kind==NamedExitMemberKind.Node && m.SubscriptionId==profile && m.NodeId is not null)
            .Select(m=>m.NodeId!).ToHashSet(StringComparer.Ordinal);

    internal static NamedGroupProfileImpact Inspect(IReadOnlyList<NamedExitGroup>? groups, ProfileReviewDiff diff)
    {
        if(groups is null) return new(0,0,0,false);
        var names=Nodes(groups,diff.ProfileId);
        if(names.Count==0) return new(0,0,0,true);
        var owners=groups.Count(g=>g.Members.Any(m=>m.Kind==NamedExitMemberKind.Node && m.SubscriptionId==diff.ProfileId));
        return new(diff.Removed.Count(x=>names.Contains(x.Id)),diff.Modified.Count(x=>names.Contains(x.Id)),owners,
            diff.IdentityVerified&&diff.ConfigurationVerified);
    }
}
