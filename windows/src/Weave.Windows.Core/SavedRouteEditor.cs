using System.Diagnostics.CodeAnalysis;

namespace Weave.Windows.Core;

// A saved-row action is a draft of one exact existing rule. Resolution and consent
// are driven by stable IDs, never display names or index fallbacks.
internal static class SavedRouteEditor
{
    internal sealed record InitialChoice(int Mode, SubscriptionRecord? Subscription, ProxyNode? Node, NamedExitGroup? Named = null);
    internal sealed record Choice<T>(T Value, string Label);

    internal static bool HasEditableName(WindowsAppRoute route) =>
        route.ProcessName is { Length: > 0 } name && name == name.Trim() && ProcessRuleCompiler.IsValidProcessName(name);

    internal static bool IsCurrent(WindowsAppRoute route, IEnumerable<WindowsAppRoute> current)
    {
        var matches = current.Where(item => string.Equals(item.ProcessName, route.ProcessName,
            StringComparison.OrdinalIgnoreCase)).Take(2).ToArray();
        return matches.Length == 1 && ReferenceEquals(matches[0], route);
    }

    private static T? Unique<T>(IEnumerable<T> items, string? id, Func<T, string> key) where T : class
    {
        if (string.IsNullOrWhiteSpace(id)) return null;
        var matches = items.Where(item => string.Equals(key(item), id, StringComparison.Ordinal)).Take(2).ToArray();
        return matches.Length == 1 ? matches[0] : null;
    }

    internal static InitialChoice Initial(WindowsAppRoute route, IEnumerable<SubscriptionRecord> subscriptions, IReadOnlyList<NamedExitGroup>? groups = null)
    {
        var mode = route.Target.Kind switch
        {
            RouteKind.Automatic => 0, RouteKind.FixedNode => 1, RouteKind.Direct => 2, RouteKind.Block => 3, RouteKind.NamedGroup => 4, _ => -1,
        };
        if (mode == 4)
        {
            try
            {
                return new(mode, null, null, Unique(groups ?? [], NamedExitGroupGraph.RouteGroup(route.Target), g => g.Id));
            }
            catch (InvalidDataException) { return new(mode, null, null); }
        }
        if (mode is not (0 or 1)) return new(mode, null, null);
        var subscription = Unique(subscriptions, route.Target.SubscriptionId, item => item.Id);
        return new(mode, subscription, InitialFixedNode(route.Target, subscription));
    }

    internal static ProxyNode? InitialFixedNode(RouteTarget? target, SubscriptionRecord? profile) =>
        target?.Kind == RouteKind.FixedNode && profile is not null &&
        string.Equals(target.SubscriptionId, profile.Id, StringComparison.Ordinal)
            ? Unique(profile.Nodes, target.NodeId, item => item.Id) : null;

    internal static IReadOnlyList<Choice<SubscriptionRecord>> SubscriptionChoices(IEnumerable<SubscriptionRecord> items) =>
        Choices(items, item => item.Id, item => item.Name);
    internal static IReadOnlyList<Choice<ProxyNode>> NodeChoices(IEnumerable<ProxyNode> items) =>
        Choices(items, item => item.Id, item => item.DisplayName);

    internal sealed record GroupProfile(string Id, Lazy<Dictionary<string, string>> Nodes);

    internal static GroupProfile[] GroupNodeLabels(IEnumerable<SubscriptionRecord> subscriptions)
    {
        var profiles = SubscriptionChoices(subscriptions);
        // If a profile contains the separator, distinct profile/node pairs can read identically.
        bool numberProfiles = profiles.Any(p => p.Label.Contains(" / ", StringComparison.Ordinal));
        return profiles.Select((profile, index) =>
        {
            var label = numberProfiles ? $"{index + 1}. {profile.Label}" : profile.Label;
            // The editor shows at most 300 candidates. Index a subscription only when first needed.
            return new GroupProfile(profile.Value.Id, new(() => NodeChoices(profile.Value.Nodes)
                .ToDictionary(n => n.Value.Id, n => $"{label} / {n.Label}", StringComparer.Ordinal)));
        }).ToArray();
    }

    internal static IEnumerable<(NamedExitMember Member, string Label)> GroupNodeCandidates(
        IEnumerable<GroupProfile> profiles, IEnumerable<NamedExitMember> members, string text)
    {
        var excluded = members.ToHashSet();
        foreach (var profile in profiles)
        foreach (var (id, label) in profile.Nodes.Value)
        {
            if (!label.Contains(text, StringComparison.OrdinalIgnoreCase)) continue;
            var member = NamedExitMember.Node(profile.Id, id);
            if (!excluded.Contains(member)) yield return (member, label);
        }
    }

    internal static bool IsCurrentAutomaticChoice(SubscriptionRecord chosen,
        IReadOnlyList<Choice<SubscriptionRecord>> profiles, IEnumerable<SubscriptionRecord> current)
    {
        if (chosen.Id != RouteTarget.AllSubscriptions)
            return TryTarget(0, chosen, null, current, out _);
        var available = current.Where(p => p.Nodes.Count > 0).ToArray();
        return profiles.Count > 0 && available.Length == profiles.Count &&
            available.ToHashSet(ReferenceEqualityComparer.Instance).SetEquals(profiles.Select(p => p.Value));
    }

    internal static IReadOnlyList<Choice<NamedExitGroup>> GroupChoices(IEnumerable<NamedExitGroup> groups) =>
        Choices(groups, group => group.Id, group => group.Name);

    private static IReadOnlyList<Choice<T>> Choices<T>(IEnumerable<T> items, Func<T, string> key,
        Func<T, string> label)
    {
        // Ambiguous IDs cannot be safely offered. Keep legitimate order, and show
        // a complete ID before a repeated name so even a long label is distinct.
        var rows = items.Where(item => !string.IsNullOrWhiteSpace(key(item)))
            .GroupBy(key, StringComparer.Ordinal).Where(group => group.Count() == 1)
            .Select(group => group.Single()).ToArray();
        var repeated = rows.GroupBy(label, StringComparer.OrdinalIgnoreCase)
            .Where(group => group.Count() > 1).Select(group => group.Key).ToHashSet(StringComparer.OrdinalIgnoreCase);
        var choices = rows.Select(item => new Choice<T>(item,
            string.IsNullOrWhiteSpace(label(item)) || repeated.Contains(label(item)) ? $"[{key(item)}] {label(item)}" : label(item))).ToArray();
        if (choices.Select(choice => choice.Label).Distinct(StringComparer.OrdinalIgnoreCase).Count() != choices.Length)
        {
            // A real name can itself resemble a decorated name. Give every row
            // its full identity and a unique presentation ordinal in that case.
            choices = rows.Select((item, i) => new Choice<T>(item, $"{i + 1}. [{key(item)}] {label(item)}")).ToArray();
        }
        return choices;
    }

    internal static bool TryTarget(int mode, SubscriptionRecord? selected, ProxyNode? node,
        IEnumerable<SubscriptionRecord> current, [NotNullWhen(true)] out RouteTarget? target,
        NamedExitGroup? named = null, IReadOnlyList<NamedExitGroup>? groups = null)
    {
        target = null;
        if (mode == 2) { target = RouteTarget.Direct(); return true; }
        if (mode == 3) { target = RouteTarget.Block(); return true; }
        if (mode == 4)
        {
            if (named is null || groups is null ||
                !ReferenceEquals(Unique(groups, named.Id, g => g.Id), named)) return false;
            try
            {
                _ = NamedExitGroupGraph.Resolve(groups, [named.Id], current.ToArray());
                target = RouteTarget.NamedGroup(named.Id);
                return true;
            }
            catch (InvalidDataException) { return false; }
        }
        if (mode is not (0 or 1) || selected is null ||
            !ReferenceEquals(Unique(current, selected.Id, item => item.Id), selected) || selected.Nodes.Count == 0)
            return false;
        if (mode == 0) { target = RouteTarget.Automatic(selected.Id); return true; }
        if (node is null || !ReferenceEquals(Unique(selected.Nodes, node.Id, item => item.Id), node)) return false;
        target = RouteTarget.Fixed(selected.Id, node.Id);
        return true;
    }

    internal static bool SameTarget(RouteTarget first, RouteTarget second) =>
        first.Kind == second.Kind && (first.Kind switch
        {
            RouteKind.Direct or RouteKind.Block => true,
            RouteKind.Automatic or RouteKind.NamedGroup => string.Equals(first.SubscriptionId, second.SubscriptionId, StringComparison.Ordinal),
            RouteKind.FixedNode => string.Equals(first.SubscriptionId, second.SubscriptionId, StringComparison.Ordinal) &&
                string.Equals(first.NodeId, second.NodeId, StringComparison.Ordinal),
            _ => false,
        });

    internal static bool TryReplacement(WindowsAppRoute original, IEnumerable<WindowsAppRoute> rules,
        int mode, SubscriptionRecord? subscription, ProxyNode? node, IEnumerable<SubscriptionRecord> subscriptions,
        [NotNullWhen(true)] out WindowsAppRoute? replacement, NamedExitGroup? named = null, IReadOnlyList<NamedExitGroup>? groups = null)
    {
        replacement = null;
        if (!IsCurrent(original, rules) || !HasEditableName(original) ||
            !TryTarget(mode, subscription, node, subscriptions, out var target, named, groups) ||
            SameTarget(original.Target, target)) return false;
        replacement = new WindowsAppRoute
        {
            ProcessName = original.ProcessName,
            DisplayName = original.DisplayName,
            Target = target,
        };
        return true;
    }
}
