namespace Weave.Windows.Core;

public static class SubscriptionReconciliation
{
    // Persisted route targets point to these IDs, not to the current row index.
    public static SubscriptionRecord PreserveNodeIds(SubscriptionRecord previous, SubscriptionRecord incoming)
    {
        var index = new Dictionary<(string, string), string>(previous.Nodes.Count);
        foreach (var node in previous.Nodes) index.TryAdd((node.RawName, node.Protocol), node.Id);
        var nodes = new List<ProxyNode>(incoming.Nodes.Count);
        foreach (var node in incoming.Nodes)
            nodes.Add(new() { Id = index.GetValueOrDefault((node.RawName, node.Protocol), node.Id),
                Name = node.Name, RawName = node.RawName, Protocol = node.Protocol, Index = node.Index });
        var updated = new SubscriptionRecord { Id = previous.Id, Name = incoming.Name, Source = incoming.Source, Payload = incoming.Payload,
            ProviderYaml = incoming.ProviderYaml, Nodes = nodes, UpdatedAt = incoming.UpdatedAt, Skipped = incoming.Skipped,
            Options = incoming.Options ?? previous.Options };
        updated.AcceptProviderUsageFrom(incoming);
        return updated;
    }
}
