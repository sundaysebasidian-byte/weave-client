namespace Weave.Windows.Core;

// One explicit node action belongs to the exact published profile and exact
// node object, including a uniquely attributable stable ID. Repainting rows
// is fine; a same-ID replacement or a different filtered scope is not.
internal sealed class NodeExitTarget(SubscriptionRecord profile, ProxyNode node)
{
    internal SubscriptionRecord Profile { get; } = profile;
    internal ProxyNode Node { get; } = node;

    internal static bool IsCurrentProfile(SubscriptionRecord? profile, IEnumerable<SubscriptionRecord> library) =>
        profile is not null && !string.IsNullOrEmpty(profile.Id) &&
        library.Count(item => string.Equals(item.Id, profile.Id, StringComparison.Ordinal)) == 1 &&
        library.Any(item => ReferenceEquals(item, profile));

    internal static bool IsCurrentNode(SubscriptionRecord profile, ProxyNode? node) =>
        node is not null && !string.IsNullOrEmpty(node.Id) &&
        profile.Nodes.Count(item => string.Equals(item.Id, node.Id, StringComparison.Ordinal)) == 1 &&
        profile.Nodes.Any(item => ReferenceEquals(item, node));

    internal bool IsCurrent(SubscriptionRecord? configured, SubscriptionRecord? shown,
        IEnumerable<SubscriptionRecord> library, IEnumerable<ProxyNode?> visible) =>
        ReferenceEquals(configured, Profile) && ReferenceEquals(shown, Profile) &&
        IsCurrentProfile(Profile, library) && IsCurrentNode(Profile, Node) &&
        visible.Count(item => ReferenceEquals(item, Node)) == 1;
}
