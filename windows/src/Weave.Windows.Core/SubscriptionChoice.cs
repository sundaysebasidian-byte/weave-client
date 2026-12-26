namespace Weave.Windows.Core;

// A node ID belongs to its subscription. Never resolve it by a name, position,
// or another provider's node with the same ID.
internal readonly record struct SubscriptionChoice(string? SubscriptionId, string? NodeId)
{
    internal (SubscriptionRecord? Subscription, ProxyNode? Node) Resolve(IEnumerable<SubscriptionRecord> records)
    {
        var subscriptionId = SubscriptionId;
        var nodeId = NodeId;
        var subscription = records.FirstOrDefault(record => record.Id == subscriptionId);
        return (subscription, subscription?.Nodes.FirstOrDefault(node => node.Id == nodeId));
    }
}
