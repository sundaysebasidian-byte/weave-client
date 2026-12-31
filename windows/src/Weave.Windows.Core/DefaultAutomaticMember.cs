using System.Collections.Frozen;
using System.Text.Json;

namespace Weave.Windows.Core;

// Exact names from the validated runtime builder, not editable UI or a
// controller-provided path. If we can't bind the entire group, diagnostics
// return unknown without changing connection startup.
internal sealed class DefaultAutomaticExit
{
    internal string Group { get; }
    private readonly FrozenSet<string> _defaults;
    private readonly FrozenDictionary<string, string> _memberIds;
    private DefaultAutomaticExit(string group, IEnumerable<string> defaults, Dictionary<string, string> members)
    {
        Group = group;
        _defaults = defaults.ToFrozenSet(StringComparer.Ordinal);
        _memberIds = members.ToFrozenDictionary(StringComparer.Ordinal);
    }

    internal static DefaultAutomaticExit? Capture(SubscriptionRecord selected, IReadOnlyCollection<SubscriptionRecord> usable, IReadOnlyList<ProxyNode>? subset = null)
    {
        if (selected.Nodes.Count is < 1 or > 50_000 || usable.Count > 256 ||
            !usable.Contains(selected) || usable.Any(p => !ValidId(p.Id)) ||
            usable.Select(p => p.Id).Distinct(StringComparer.Ordinal).Count() != usable.Count) return null;
        var members = new Dictionary<string, string>(StringComparer.Ordinal);
        var ids = new HashSet<string>(StringComparer.Ordinal);
        bool limited=subset is { Count: > 0 };
        foreach (var node in limited ? subset! : selected.Nodes)
        {
            if (!ValidId(node.Id) || node.RawName is not { Length: > 0 and <= 4096 } ||
                !ids.Add(node.Id) || !members.TryAdd(MihomoConfigBuilder.NodePrefix(selected.Id) + node.RawName, node.Id)) return null;
        }
        var group=limited ? DefaultNodeSubset.GroupName : MihomoConfigBuilder.AutomaticGroup(selected);
        var defaults=usable.Where(p=>!ReferenceEquals(p,selected)).Select(MihomoConfigBuilder.AutomaticGroup).Prepend(group);
        return new(group, defaults, members);
    }

    internal static bool ValidId(string? id) => id is { Length: > 0 and <= 80 } &&
        id.All(c => char.IsAsciiLetterOrDigit(c) || c is '_' or '-');

    // Pinned Mihomo proxy GET returns the Proxy MarshalJSON object, not a
    // {"proxies":...} envelope. Exact group roster excludes foreign nodes,
    // empty fallback, duplicate names and stale provider payloads.
    internal bool MatchesDefault(JsonElement value) =>
        ReadGroup(value, "DEFAULT", "Selector", _defaults, out var now) && now == Group;

    internal string? ReadMember(JsonElement value)
    {
        // A load balancer has no single member at a time.
        if (!ReadGroup(value, Group, "URLTest", _memberIds.Keys, out var now) && !ReadGroup(value, Group, "Fallback", _memberIds.Keys, out now) ||
            !value.TryGetProperty("fixed", out var fixedName) || fixedName.ValueKind != JsonValueKind.String ||
            fixedName.GetString() != "" || !_memberIds.TryGetValue(now!, out var id)) return null;
        return id;
    }

    private static bool ReadGroup(JsonElement value, string name, string type, IEnumerable<string> expected, out string? now)
    {
        now = null;
        if (value.ValueKind != JsonValueKind.Object || !Text(value, "name", name) || !Text(value, "type", type) ||
            !value.TryGetProperty("now", out var chosen) || chosen.ValueKind != JsonValueKind.String ||
            !value.TryGetProperty("all", out var all) || all.ValueKind != JsonValueKind.Array ||
            all.GetArrayLength() is < 1 or > 50_000) return false;
        var names = new HashSet<string>(StringComparer.Ordinal);
        foreach (var item in all.EnumerateArray())
            if (item.ValueKind != JsonValueKind.String || item.GetString() is not { Length: > 0 and <= 4200 } member ||
                !names.Add(member)) return false;
        now = chosen.GetString();
        return now is not null && names.Contains(now) && names.SetEquals(expected);
    }

    private static bool Text(JsonElement value, string key, string expected) =>
        value.TryGetProperty(key, out var field) && field.ValueKind == JsonValueKind.String && field.GetString() == expected;
}

internal sealed record AutomaticMemberSample(string Profile, string Name, string Protocol, DateTimeOffset ReadAt)
{
    internal static bool Eligible(DashboardExitView? view) =>
        view is { Source: DashboardExitSource.Applied, Selection.Kind: DashboardExitKind.Automatic,
            Selection.Profile: { }, Selection.NodeCount: > 0 };

    // Resolve only against the actual applied profile. A replacement library
    // record with the same ID, or a new editable selection, cannot lend a name.
    internal static AutomaticMemberSample? Resolve(DashboardExitView? view, string? memberId, DateTimeOffset readAt)
    {
        if (!Eligible(view) || !DefaultAutomaticExit.ValidId(memberId)) return null;
        var selection = view!.Value.Selection;
        if (selection.SubsetMemberIds.Count>0 && !selection.SubsetMemberIds.Contains(memberId!,StringComparer.Ordinal)) return null;
        var profile = selection.Profile!;
        if (profile.Nodes.Count != selection.NodeCount) return null;
        var matches = profile.Nodes.Where(n => n.Id == memberId).Take(2).ToArray();
        if (matches.Length != 1) return null;
        var node = matches[0];
        var label = profile.Nodes.Count(n => n.DisplayName == node.DisplayName) > 1 ? node.RawName : node.DisplayName;
        return new(selection.ProfileName, label, node.Protocol.ToUpperInvariant(), readAt);
    }

    internal static async Task<AutomaticMemberSample?> ReadAsync(DashboardExitView? view, Func<bool> stillCurrent,
        Func<CancellationToken, Task<string?>> read, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (!Eligible(view) || !stillCurrent()) return null;
        var id = await read(token).ConfigureAwait(false);
        var at = DateTimeOffset.UtcNow;
        token.ThrowIfCancellationRequested();
        var sample = stillCurrent() ? Resolve(view, id, at) : null;
        token.ThrowIfCancellationRequested();
        return stillCurrent() ? sample : null;
    }
}
