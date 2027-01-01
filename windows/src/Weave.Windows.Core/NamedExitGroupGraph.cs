using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Serialization;

namespace Weave.Windows.Core;

// Typed, user-authored presentation and routing policy; no arbitrary YAML,
// scripts, DNS directives, local paths or inferred provider membership.
public enum NamedExitStrategy { Select, Latency, Failover, LoadBalance }
public enum NamedExitMemberKind { Node, Group }

public sealed record NamedExitMember(
    NamedExitMemberKind Kind,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? SubscriptionId = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? NodeId = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? GroupId = null)
{
    public static NamedExitMember Node(string profile, string node) => new(NamedExitMemberKind.Node, profile, node, null);
    public static NamedExitMember Group(string group) => new(NamedExitMemberKind.Group, null, null, group);
}

public sealed record NamedExitGroup(string Id, string Name, NamedExitStrategy Strategy, NamedExitMember[] Members,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] NamedExitMember? Selection = null);

internal sealed record NamedExitLeaf(string SubscriptionId, string NodeId, string RawName, string RuntimeName);
internal sealed record NamedExitRuntimeGroup(string Id, string RuntimeName, NamedExitStrategy Strategy, string[] Members,
    string? RequiredSelection);
internal sealed record NamedExitRuntimePlan(NamedExitLeaf[] Leaves, NamedExitRuntimeGroup[] Groups)
{
    internal string[] RequiredSubscriptions => Leaves.Select(l => l.SubscriptionId).Distinct(StringComparer.Ordinal).ToArray();
}

// Validate graph shape at persistence/IPC boundary, and resolve only the active
// branch against the *current* screened provider snapshot. A missing member in
// an active group blocks connection; an unrelated stale group remains editable.
internal static class NamedExitGroupGraph
{
    internal const int MaxGroups = 32, MaxMembers = 128, MaxChildren = 8, MaxDepth = 4;
    internal const string SelectionPrefix = "weave-authored-group-";
    internal static string NewId() => Guid.NewGuid().ToString("D");
    internal static bool ValidId(string? value) => value is { Length: 36 } && Guid.TryParseExact(value, "D", out var parsed) && parsed.ToString("D") == value;
    internal static string SelectionId(string groupId) => ValidId(groupId) ? SelectionPrefix + groupId : throw Invalid();
    internal static string? SelectedGroup(string? selection)
    {
        if (selection is null || !selection.StartsWith(SelectionPrefix, StringComparison.Ordinal)) return null;
        var id = selection[SelectionPrefix.Length..];
        return ValidId(id) ? id : throw Invalid();
    }
    internal static string RuntimeGroup(string id) => ValidId(id) ? "WEAVE-AUTHORED-GROUP-" + id : throw Invalid();

    // Hash tuple, not concatenation with an ambiguous '-' separator; no display
    // name is ever a runtime token. IDs are ASCII, so NUL is a unique delimiter.
    internal static string RuntimeLeaf(string profile, string node)
    {
        if (!DefaultAutomaticExit.ValidId(profile) || !DefaultAutomaticExit.ValidId(node)) throw Invalid();
        return "WEAVE-AUTHORED-LEAF-" + Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(profile + "\0" + node))).ToLowerInvariant();
    }

    internal static IReadOnlyDictionary<string, NamedExitGroup> Validate(IReadOnlyCollection<NamedExitGroup> groups)
    {
        if (groups is null || groups.Count > MaxGroups) throw Invalid();
        var ids = new Dictionary<string, NamedExitGroup>(StringComparer.Ordinal);
        var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var g in groups)
        {
            if (g is null || !ValidId(g.Id) || !Enum.IsDefined(g.Strategy) ||
                g.Name is not { Length: > 0 and <= 40 } || g.Name != g.Name.Trim() ||
                !ValidName(g.Name) || !ids.TryAdd(g.Id, g) ||
                g.Members is not { Length: >= 1 and <= MaxMembers }) throw Invalid();
            if (!names.Add(g.Name.Normalize(NormalizationForm.FormC)))
                throw new InvalidDataException(L.T("策略组名称已存在，请换一个名称。"));
            var seen = new HashSet<NamedExitMember>();
            foreach (var m in g.Members)
            {
                if (m is null || !ValidMember(m) || !seen.Add(m)) throw Invalid();
            }
            // Android's current backup contract distinguishes literal node
            // membership from child-group composition, so do not silently
            // invent a hybrid graph that other platforms cannot restore.
            var nested = g.Members[0].Kind == NamedExitMemberKind.Group;
            if (g.Members.Any(m => (m.Kind == NamedExitMemberKind.Group) != nested) ||
                nested && g.Members.Length > MaxChildren) throw Invalid();
            if (g.Strategy == NamedExitStrategy.Select ? g.Selection is null || !seen.Contains(g.Selection) : g.Selection is not null)
                throw Invalid();
        }

        // Longest path, not a visited shortcut that could hide a longer path
        // through a previously checked shared child. Only group edges count.
        var visiting = new HashSet<string>(StringComparer.Ordinal);
        var depths = new Dictionary<string, int>(StringComparer.Ordinal);
        int Depth(string id)
        {
            if (depths.TryGetValue(id, out var known)) return known;
            if (!ids.TryGetValue(id, out var g) || !visiting.Add(id)) throw Invalid();
            int depth = 1;
            foreach (var m in g.Members)
                if (m.Kind == NamedExitMemberKind.Group)
                    depth = Math.Max(depth, 1 + Depth(m.GroupId!));
            visiting.Remove(id);
            if (depth > MaxDepth) throw Invalid();
            depths.Add(id, depth);
            return depth;
        }
        foreach (var id in ids.Keys) _ = Depth(id);
        return ids;
    }

    internal static string RouteGroup(RouteTarget target)
    {
        if (target.Kind != RouteKind.NamedGroup || target.NodeId is not null || target.Words is not null ||
            SelectedGroup(target.SubscriptionId) is not { } id) throw Invalid();
        return id;
    }

    internal static NamedExitRuntimePlan ForConnection(IReadOnlyCollection<SubscriptionRecord> sources,
        IEnumerable<WindowsAppRoute> routes, string? selectedSubscriptionId, WindowsNetworkOptions options)
    {
        if (options.RoutingMode == RoutingMode.Direct) return new([], []);
        var selected = SelectedGroup(selectedSubscriptionId);
        var requested = (options.RoutingMode == RoutingMode.Rule
            ? routes.Select(r=>r.Target).Concat(options.Services.Select(r=>r.Target))
                .Where(t=>t.Kind == RouteKind.NamedGroup).Select(RouteGroup)
            : Enumerable.Empty<string>()).ToList();
        if (selected is not null) requested.Insert(0,selected);
        return requested.Count==0 ? new([],[]) : Resolve(options.NamedGroups, requested, sources);
    }

    internal static NamedExitRuntimePlan Resolve(IReadOnlyCollection<NamedExitGroup> groups, IEnumerable<string> activeGroupIds,
        IReadOnlyCollection<SubscriptionRecord> library)
    {
        var all = Validate(groups);
        var providers = new Dictionary<string, SubscriptionRecord>(StringComparer.Ordinal);
        if (library is null || library.Count > 256) throw Invalid();
        foreach (var profile in library)
            if (profile is null || !DefaultAutomaticExit.ValidId(profile.Id) ||
                profile.Id.StartsWith(SelectionPrefix, StringComparison.Ordinal) || !providers.TryAdd(profile.Id, profile)) throw Invalid();

        var leaves = new Dictionary<(string, string), NamedExitLeaf>();
        var compiled = new Dictionary<string, NamedExitRuntimeGroup>(StringComparer.Ordinal);
        var ordered = new List<NamedExitRuntimeGroup>();
        var nodeMaps = new Dictionary<string, IReadOnlyDictionary<string, ProxyNode>>(StringComparer.Ordinal);
        string Leaf(NamedExitMember m)
        {
            var key = (m.SubscriptionId!, m.NodeId!);
            if (leaves.TryGetValue(key, out var existing)) return existing.RuntimeName;
            if (!providers.TryGetValue(key.Item1, out var source) || source.Nodes is null || source.Nodes.Count is < 1 or > 50_000) throw Missing();
            if (!nodeMaps.TryGetValue(key.Item1, out var nodes))
            {
                var map = new Dictionary<string, ProxyNode>(StringComparer.Ordinal);
                var raw = new HashSet<string>(StringComparer.Ordinal);
                foreach (var n in source.Nodes)
                    if (n is null || !DefaultAutomaticExit.ValidId(n.Id) || n.RawName is not { Length: > 0 and <= 4096 } ||
                        !map.TryAdd(n.Id, n) || !raw.Add(n.RawName)) throw Missing();
                nodes = map; nodeMaps.Add(key.Item1, nodes);
            }
            if (!nodes.TryGetValue(key.Item2, out var node)) throw Missing();
            var leaf = new NamedExitLeaf(key.Item1, key.Item2, node.RawName, RuntimeLeaf(key.Item1, key.Item2));
            leaves.Add(key, leaf);
            return leaf.RuntimeName;
        }
        string Group(string id)
        {
            if (compiled.TryGetValue(id, out var prior)) return prior.RuntimeName;
            if (!all.TryGetValue(id, out var g)) throw Missing();
            var members = new List<string>(g.Members.Length);
            string? requested = null;
            foreach (var m in g.Members)
            {
                var token = m.Kind == NamedExitMemberKind.Node ? Leaf(m) : Group(m.GroupId!);
                members.Add(token);
                if (m == g.Selection) requested = token;
            }
            if (members.Distinct(StringComparer.Ordinal).Count() != members.Count) throw Invalid();
            // Mihomo starts a fresh selector at the first explicitly selected
            // entry (store-selected=false). Preserve authored fallback order;
            // only the explicit manual Select presentation is moved first.
            if (requested is not null)
            {
                members.Remove(requested);
                members.Insert(0, requested);
            }
            var row = new NamedExitRuntimeGroup(id, RuntimeGroup(id), g.Strategy, members.ToArray(), requested);
            compiled.Add(id, row); ordered.Add(row);
            return row.RuntimeName;
        }
        foreach (var id in activeGroupIds.Distinct(StringComparer.Ordinal)) _ = Group(id);
        return new(leaves.Values.ToArray(), ordered.ToArray());
    }

    private static bool ValidName(string name)
    {
        for (int i = 0; i < name.Length; i++)
        {
            if (char.IsControl(name[i]) || char.IsLowSurrogate(name[i])) return false;
            if (char.IsHighSurrogate(name[i]) && (++i >= name.Length || !char.IsLowSurrogate(name[i]))) return false;
        }
        return true;
    }

    private static bool ValidMember(NamedExitMember m) => m.Kind switch
    {
        NamedExitMemberKind.Node => DefaultAutomaticExit.ValidId(m.SubscriptionId) && DefaultAutomaticExit.ValidId(m.NodeId) &&
            m.GroupId is null && !m.SubscriptionId!.StartsWith(SelectionPrefix, StringComparison.Ordinal),
        NamedExitMemberKind.Group => m.SubscriptionId is null && m.NodeId is null && ValidId(m.GroupId),
        _ => false,
    };
    private static InvalidDataException Invalid() => new(L.T("自定义策略组无效：检查名称、成员、选择与嵌套关系。"));
    private static InvalidDataException Missing() => new(L.T("自定义策略组的节点或订阅已不可用。请重新选择，不会扩大出口范围。"));
}
