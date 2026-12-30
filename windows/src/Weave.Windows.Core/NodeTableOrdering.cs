namespace Weave.Windows.Core;

internal enum NodeTableOrder { Latency, Catalog, Name, NeedsCheck }

// Session-only presentation. Generic rows are returned by exact reference;
// no node, history, stored order, active exit, or probe cohort is changed.
internal static class NodeTableOrdering
{
    internal static T[] Rank<T>(T[] rows, NodeTableOrder order, Func<T, ProxyNode> node,
        Func<T, bool> tested, Func<T, int?> delay) => order switch
    {
        // Preserve the exact original default ranking including stable ties.
        NodeTableOrder.Latency => rows.Any(tested)
            ? rows.OrderBy(row => delay(row) ?? int.MaxValue).ThenBy(row => node(row).Index).ToArray()
            : rows.OrderBy(row => node(row).Index).ToArray(),
        NodeTableOrder.Catalog => rows.OrderBy(row => node(row).Index).ToArray(),
        NodeTableOrder.Name => rows.OrderBy(row => node(row).DisplayName, StringComparer.OrdinalIgnoreCase)
            .ThenBy(row => node(row).Index).ToArray(),
        // Last failed observation first, then never measured, then the last
        // measured successes by delay. This is history, not a new health claim.
        NodeTableOrder.NeedsCheck => rows.OrderBy(row => tested(row) ? delay(row).HasValue ? 2 : 0 : 1)
            .ThenBy(row => tested(row) ? delay(row) ?? int.MaxValue : int.MaxValue)
            .ThenBy(row => node(row).Index).ToArray(),
        _ => throw new ArgumentOutOfRangeException(nameof(order)),
    };

    internal static string Label(NodeTableOrder order, string language) => L.Translate(order switch
    {
        NodeTableOrder.Latency => "延迟优先",
        NodeTableOrder.Catalog => "原顺序",
        NodeTableOrder.Name => "按名称",
        NodeTableOrder.NeedsCheck => "待测优先",
        _ => throw new ArgumentOutOfRangeException(nameof(order)),
    }, language);
}
