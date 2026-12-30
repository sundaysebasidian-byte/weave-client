namespace Weave.Windows.Core;

// Preserves a saved hop which the local list cannot currently display. These
// values belong to preference persistence only; connection routing still
// requires the user to choose a currently available subscription and node.
internal sealed class UnresolvedChainSelection
{
    private string? missingSubscription, nodeOwner, missingNode;

    public void Restore(string? savedSubscription, string? savedNode,
        string? selectedSubscription, string? selectedNode)
    {
        missingSubscription = savedSubscription != selectedSubscription ? savedSubscription : null;
        missingNode = savedSubscription is not null && savedNode != selectedNode ? savedNode : null;
        nodeOwner = missingNode is null ? null : savedSubscription;
    }

    public void SelectSubscription(string? selected)
    {
        if (selected is null) return;
        missingSubscription = null;
        if (selected != nodeOwner) nodeOwner = missingNode = null;
    }

    public void SelectNode(string? selected)
    {
        if (selected is not null) nodeOwner = missingNode = null;
    }

    public (string? Subscription, string? Node) ForStorage(string? selectedSubscription, string? selectedNode)
    {
        var subscription = selectedSubscription ?? missingSubscription;
        return (subscription, selectedNode ?? (subscription is not null && subscription == nodeOwner ? missingNode : null));
    }
}
