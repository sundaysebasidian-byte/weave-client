using System.Globalization;

namespace Weave.Windows.Core;

internal static class SubscriptionNodeLabels
{
    /// <summary>Display-only labels in provider order; no IDs, addresses, or connection data.</summary>
    internal static string?[] Build(IReadOnlyList<ProxyNode> nodes)
    {
        if (nodes.Count < 2) return Array.Empty<string?>();
        // Zero: unchanged literal. Positive: next ordinal for a colliding name.
        var ordinals = new Dictionary<string, int>(nodes.Count, StringComparer.Ordinal);
        var hasDuplicates = false;
        foreach (var node in nodes)
        {
            if (ordinals.TryAdd(node.Name, 0)) continue;
            ordinals[node.Name] = 1;
            hasDuplicates = true;
        }
        if (!hasDuplicates) return Array.Empty<string?>();

        var labels = new string?[nodes.Count];
        for (var i = 0; i < labels.Length; i++)
        {
            var name = nodes[i].Name;
            var ordinal = ordinals[name];
            if (ordinal == 0) continue;
            string label;
            do
            {
                label = "#" + ordinal.ToString(CultureInfo.InvariantCulture) + " " + name;
                ordinal++;
            }
            while (ordinals.ContainsKey(label)); // Preserve any literal provider name.
            labels[i] = label;
            ordinals[name] = ordinal;
        }
        return labels;
    }
}
