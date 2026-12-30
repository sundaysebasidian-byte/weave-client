namespace Weave.Windows.Core;

/// <summary>Home's five quick exit cards, with the explicit current choice retained.
/// Equivalent to stable delay/index ranking followed by the existing selected-node substitution.</summary>
public static class QuickNodeRanking
{
    public static List<ProxyNode> TopFive(IReadOnlyList<ProxyNode> nodes, NodeHistory history, ProxyNode? current)
    {
        const int limit = 5;
        var best = new (ProxyNode Node, int Score)[Math.Min(limit, nodes.Count)];
        var count = 0;
        var hasCurrent = false;
        foreach (var node in nodes)
        {
            if (ReferenceEquals(node, current)) hasCurrent = true;
            var seen = history.Latest(node.Id);
            var score = seen.Tested ? seen.Last ?? int.MaxValue - 1 : int.MaxValue;

            // A strict comparison preserves catalog order when both old sort
            // keys tie, including duplicate records in malformed catalogs.
            int at = count;
            while (at > 0)
            {
                var prior = best[at - 1];
                if (score > prior.Score || (score == prior.Score && node.Index >= prior.Node.Index)) break;
                at--;
            }
            if (at == best.Length) continue;
            if (count < best.Length) count++;
            for (int i = count - 1; i > at; i--) best[i] = best[i - 1];
            best[at] = (node, score);
        }

        var ranked = new List<ProxyNode>(count);
        for (int i = 0; i < count; i++) ranked.Add(best[i].Node);
        if (current is not null && hasCurrent && ranked.Count > 0 && !ranked.Contains(current))
            ranked[^1] = current;
        return ranked;
    }
}
