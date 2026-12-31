namespace Weave.Windows.Core;

public static class ProcessRuleCompiler
{
    public static IReadOnlyList<string> Compile(
        IEnumerable<WindowsAppRoute> routes,
        IReadOnlyDictionary<string, SubscriptionRecord> subscriptions, IReadOnlySet<string>? namedGroupIds = null)
    {
        var rules = new List<string>();
        var processes = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var route in routes.OrderBy(item => item.ProcessName.Trim(), StringComparer.OrdinalIgnoreCase))
        {
            var name = route.ProcessName.Trim();
            if (!IsValidProcessName(name))
            {
                throw new InvalidDataException(L.T("请输入不含逗号的 Windows .exe 进程名，例如 chrome.exe"));
            }
            var target = CompileTarget(route.Target, subscriptions, route.DisplayName, namedGroupIds);
            if (!processes.TryAdd(name, target))
            {
                if (processes[name] != target) throw new InvalidDataException(L.F($"应用规则重复且目标冲突：{name}"));
                continue;
            }
            rules.Add($"PROCESS-NAME,{Escape(name)},{Escape(target)}");
        }

        return rules;
    }

    // Shared with the explicit executable-file chooser; this accepts a basename, not a path.
    internal static bool IsValidProcessName(string name) =>
        name.Length > 4 && name.Length <= 255 && name.EndsWith(".exe", StringComparison.OrdinalIgnoreCase) &&
        !name.Any(ch => char.IsControl(ch) || ch is ',' or '/' or '\\' or ':' or '*' or '?' or '"' or '<' or '>' or '|');

    internal static WindowsAppRoute NormalizeForSave(WindowsAppRoute route,
        IEnumerable<SubscriptionRecord> subscriptions, IReadOnlySet<string>? namedGroupIds = null)
    {
        var name = Path.GetFileName(route.ProcessName.Trim());
        if (name != name.Trim() || !IsValidProcessName(name))
        {
            throw new InvalidDataException(L.T("请输入不含逗号的 Windows .exe 进程名，例如 chrome.exe"));
        }

        var normalized = new WindowsAppRoute
        {
            ProcessName = name,
            DisplayName = string.IsNullOrWhiteSpace(route.DisplayName) ? name : route.DisplayName.Trim(),
            Target = route.Target,
        };
        // Only the new or replacement rule is validated. Existing unresolved
        // rules remain visible and removable; no saved snapshot is rewritten.
        // Direct and block rules need neither subscriptions nor nodes.
        var targets = normalized.Target.Kind is RouteKind.Automatic or RouteKind.FixedNode
            ? subscriptions.ToDictionary(record => record.Id, StringComparer.Ordinal)
            : new Dictionary<string, SubscriptionRecord>();
        _ = CompileTarget(normalized.Target, targets, normalized.DisplayName, namedGroupIds);
        return normalized;
    }

    public static string CompileTarget(
        RouteTarget target,
        IReadOnlyDictionary<string, SubscriptionRecord> subscriptions,
        string owner, IReadOnlySet<string>? namedGroupIds = null)
    {
        return target.Kind switch
        {
            RouteKind.Direct => "DIRECT",
            RouteKind.Block => "REJECT",
            RouteKind.Automatic => AutomaticGroup(target, subscriptions, owner),
            RouteKind.FixedNode => FixedGroup(target, subscriptions, owner),
            RouteKind.NamedGroup => NamedGroup(target,namedGroupIds),
            _ => throw new InvalidDataException(L.F($"{owner} 的分流目标无效")),
        };
    }

    private static string NamedGroup(RouteTarget target, IReadOnlySet<string>? ids)
    {
        var id = NamedExitGroupGraph.RouteGroup(target);
        if (ids is null || !ids.Contains(id)) throw new InvalidDataException(L.T("自定义策略组不可用，请重新选择。"));
        return NamedExitGroupGraph.RuntimeGroup(id);
    }

    public static string AutomaticGroup(RouteTarget target, IReadOnlyDictionary<string, SubscriptionRecord> subscriptions, string owner)
    {
        var nodes = target.IsShared ? subscriptions.Values.SelectMany(item => item.Nodes) : RequireSubscriptionRecord(target, subscriptions, owner).Nodes;
        if (!nodes.Any(target.Accepts)) throw new InvalidDataException(L.F($"{owner}：没有名称包含“{target.Words}”的节点。"));
        return MihomoConfigBuilder.AutomaticGroup(target.SubscriptionId!, target.Words);
    }

    public static string FixedGroup(RouteTarget target, IReadOnlyDictionary<string, SubscriptionRecord> subscriptions, string owner)
    {
        var subscription = RequireSubscriptionRecord(target, subscriptions, owner);
        var nodeId = target.NodeId ?? throw new InvalidDataException(L.F($"{owner} 没有指定节点"));
        if (subscription.Nodes.All(node => !node.Id.Equals(nodeId, StringComparison.Ordinal)))
        {
            throw new InvalidDataException(L.F($"{owner} 指向的节点已经不存在"));
        }

        return $"node-{subscription.Id}-{nodeId}";
    }

    private static SubscriptionRecord RequireSubscriptionRecord(RouteTarget target, IReadOnlyDictionary<string, SubscriptionRecord> subscriptions, string owner)
    {
        var id = target.SubscriptionId ?? throw new InvalidDataException(L.F($"{owner} 没有指定订阅"));
        if (!subscriptions.TryGetValue(id, out var subscription) || subscription.Nodes.Count == 0)
        {
            throw new InvalidDataException(L.F($"{owner} 指向的订阅不可用"));
        }

        return subscription;
    }

    private static string Escape(string value) => value.Replace("\\", "\\\\").Replace(",", "\\,");
}
