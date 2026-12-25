using System.Globalization;

namespace Weave.Windows.Core;

/// <summary>
/// Adds UI-only labels for ambiguous shortened names, in original provider order.
/// The full catalog is passed before ranking or filtering. No raw names, server fields or IDs
/// inform the added hint, and the returned labels never enter the model or persisted selection.
/// </summary>
internal static class NodePickerLabels
{
    internal static readonly IReadOnlyDictionary<ProxyNode, string> Empty =
        new Dictionary<ProxyNode, string>(ReferenceEqualityComparer.Instance);

    internal static IReadOnlyDictionary<ProxyNode, string> Build(IReadOnlyList<ProxyNode> providerOrder)
    {
        var used = new HashSet<string>(StringComparer.Ordinal);
        HashSet<string>? duplicateNames = null;
        foreach (var node in providerOrder)
            if (!used.Add(node.Name))
                (duplicateNames ??= new HashSet<string>(StringComparer.Ordinal)).Add(node.Name);
        if (duplicateNames is null) return Empty;

        var counts = new Dictionary<string, int>(duplicateNames.Count, StringComparer.Ordinal);
        var labels = new Dictionary<ProxyNode, string>(ReferenceEqualityComparer.Instance);
        foreach (var node in providerOrder)
        {
            if (!duplicateNames.Contains(node.Name) || labels.ContainsKey(node)) continue;
            var ordinal = counts.GetValueOrDefault(node.Name) + 1;
            counts[node.Name] = ordinal;
            var label = string.Create(CultureInfo.InvariantCulture, $"#{ordinal} {node.Name}");
            // Never impersonate a distinct provider label, including one already starting with "#1".
            for (var suffix = 2; !used.Add(label); suffix++)
                label = string.Create(CultureInfo.InvariantCulture, $"#{ordinal} ({suffix}) {node.Name}");
            labels.Add(node, label);
        }
        return labels;
    }
}
