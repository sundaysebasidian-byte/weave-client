namespace Weave.Windows.Core;

public static class SubscriptionReconciliation
{
    internal static (ProxyNode? Node, string? MissingId) RebindFixedExit(SubscriptionRecord updated, string? pinnedId)
    {
        if (pinnedId is null) return (null, null); // Explicit automatic.
        var node = updated.Nodes.FirstOrDefault(row => string.Equals(row.Id, pinnedId, StringComparison.Ordinal));
        return (node, node is null ? pinnedId : null);
    }

    // Persisted route targets point to these IDs, not to the current row index.
    public static SubscriptionRecord PreserveNodeIds(SubscriptionRecord previous, SubscriptionRecord incoming)
    {
        var index = new Dictionary<(string, string), string>(previous.Nodes.Count);
        foreach (var node in previous.Nodes) index.TryAdd((node.RawName, node.Protocol), node.Id);
        var nodes = new List<ProxyNode>(incoming.Nodes.Count);
        foreach (var node in incoming.Nodes)
            nodes.Add(new() { Id = index.GetValueOrDefault((node.RawName, node.Protocol), node.Id),
                Name = node.Name, RawName = node.RawName, Protocol = node.Protocol, Index = node.Index });
        return new() { Id = previous.Id, Name = incoming.Name, Source = incoming.Source, Payload = incoming.Payload,
            ProviderYaml = incoming.ProviderYaml, Nodes = nodes, UpdatedAt = incoming.UpdatedAt };
    }
}
