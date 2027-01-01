namespace Weave.Windows.Core;

// Deterministic user-input checks before saving a connection draft or stopping
// an already-working session. Existing builders remain authoritative for
// provider/config integrity, runtime ports, TUN addresses, geodata and core
// startup; this method neither creates runtime files nor touches the network.
internal static class ConnectionInputPreflight
{
    // Startup and tray actions share this presence check. Validate still resolves
    // the exact group and rejects missing members before a connection can start.
    internal static bool HasExitSelection(RoutingMode mode, SubscriptionRecord? subscription, string? namedDefault) =>
        mode == RoutingMode.Direct || mode is RoutingMode.Rule or RoutingMode.Global &&
        (subscription is not null || namedDefault is not null);

    internal static void Validate(IReadOnlyList<SubscriptionRecord> library, IReadOnlyList<WindowsAppRoute> routes,
        SubscriptionRecord? exit, ProxyNode? exitNode, SubscriptionRecord? entry, ProxyNode? entryNode,
        bool chainRequested, WindowsNetworkOptions options, string? namedDefault = null)
    {
        MihomoConfigBuilder.ValidateDnsOptions(options);
        _ = NameRules.Parse(options.NameRulesText);
        // Direct mode intentionally ignores inactive subscriptions, chain and
        // app rules. Global mode ignores rule-only route/draft inputs.
        if (options.RoutingMode == RoutingMode.Direct) { _ = DefaultNodeSubset.Validate(null,null,options); return; }
        if (options.RoutingMode is not (RoutingMode.Rule or RoutingMode.Global))
            throw new InvalidDataException(L.T("路由模式无效，请重新选择"));
        if(namedDefault is not null)
        {
            if(!NamedExitGroupGraph.ValidId(namedDefault)||exit is not null||exitNode is not null||
                chainRequested||ProxyChain.Enabled(options)||options.DefaultGroupNodeIds.Count!=0)
                throw new InvalidDataException(L.T("自定义策略组不能同时选择固定节点、链式代理或默认自动子集。"));
        }
        else
        {
            if (exit is null || !IsCurrent(library, exit)) throw new InvalidDataException(L.T("请先选择订阅"));
            if (exit.Nodes.Count == 0)
                throw new InvalidDataException(L.T("没有可用订阅，请先导入 Clash/Mihomo 节点"));
            if (exitNode is not null && !IsCurrentNode(exit, exitNode))
                throw new InvalidDataException(L.T("所选节点已不存在，请重新选择"));
        }

        _ = DefaultNodeSubset.Validate(exit,exitNode?.Id,options);

        if (chainRequested != ProxyChain.Enabled(options))
            throw new InvalidDataException(L.T("链式代理需要明确选择入口和出口两个节点，不能使用自动节点"));
        if (chainRequested)
        {
            if (entry is null || !IsCurrent(library, entry) || entry.Id != options.ChainEntrySubscriptionId)
                throw new InvalidDataException(L.T("入口订阅不可用，请重新选择"));
            if (entryNode is null || !IsCurrentNode(entry, entryNode) || entryNode.Id != options.ChainEntryNodeId)
                throw new InvalidDataException(L.T("入口节点不可用，请重新选择"));
        }

        IReadOnlyList<WindowsAppRoute> activeRoutes = options.RoutingMode == RoutingMode.Rule ? routes : Array.Empty<WindowsAppRoute>();
        var selected=namedDefault is null ? exit!.Id : NamedExitGroupGraph.SelectionId(namedDefault);
        var named=NamedExitGroupGraph.ForConnection(library,activeRoutes,selected,options);
        var namedIds=named.Groups.Select(g=>g.Id).ToHashSet(StringComparer.Ordinal);
        var usable = MihomoConfigBuilder.RequiredSubscriptions(library, activeRoutes, selected, options);
        var byId = new Dictionary<string, SubscriptionRecord>(StringComparer.Ordinal);
        foreach (var record in usable)
        {
            if (!System.Text.RegularExpressions.Regex.IsMatch(record.Id, "^[a-zA-Z0-9_-]{1,80}$") ||
                !byId.TryAdd(record.Id, record))
                throw new InvalidDataException(L.T("订阅标识无效"));
        }
        // Validate against the same exact scoped IDs as the runtime builder.
        // Chain build is pure and uses the existing protocol and raw-node
        // rules (including same-node and nested dialer rejection).
        if (chainRequested) _ = ProxyChain.Build(byId, exit!, exitNode?.Id, options);
        if (options.RoutingMode != RoutingMode.Rule) return;
        _ = ProcessRuleCompiler.Compile(activeRoutes, byId,namedIds);
        ServiceRoutes.Validate(options.Services);
        foreach (var route in options.Services) _ = ProcessRuleCompiler.CompileTarget(route.Target, byId, route.DisplayName,namedIds);
    }

    private static bool IsCurrent(IReadOnlyList<SubscriptionRecord> library, SubscriptionRecord record) =>
        library.Count(item => item.Id == record.Id) == 1 && library.Any(item => ReferenceEquals(item, record));

    private static bool IsCurrentNode(SubscriptionRecord profile, ProxyNode node) =>
        node.Id.Length > 0 && profile.Nodes.Count(item => item.Id == node.Id) == 1 &&
        profile.Nodes.Any(item => ReferenceEquals(item, node));
}
