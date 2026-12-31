using System.Text;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

// Capture immutable text and exact node references on the UI thread. Worker
// comparison never reads mutable selectors/collections or outputs source URLs,
// server addresses, credentials, or YAML fields.
internal sealed record ProfileReviewInput(string Id, string Name, string Source, string Payload, string ProviderYaml, ProxyNode[] Nodes)
{
    internal static ProfileReviewInput Capture(SubscriptionRecord record) =>
        new(record.Id, record.Name, record.Source, record.Payload, record.ProviderYaml, record.Nodes.ToArray());

    internal bool Matches(SubscriptionRecord record) => Id == record.Id && Name == record.Name && Source == record.Source &&
        Payload == record.Payload && ProviderYaml == record.ProviderYaml &&
        Nodes.SequenceEqual(record.Nodes, ReferenceEqualityComparer.Instance);
}

internal readonly record struct ProfileReviewNode(string Id, string Name);
internal readonly record struct ProfileReviewImpact(int RemovedRules, int ModifiedRules, int AutomaticRules,
    bool FixedRemoved, bool FixedModified, bool EntryRemoved, bool EntryModified);

internal sealed record ProfileReviewDiff(string ProfileId, string BeforeName, int BeforeCount, int AfterCount,
    bool IdentityVerified, bool ConfigurationVerified, ProfileReviewNode[] Added, ProfileReviewNode[] Removed,
    ProfileReviewNode[] Modified, bool SourceChanged, bool NameChanged, bool RetainedOrderChanged,
    bool ProviderChanged, bool PayloadChanged)
{
    internal static ProfileReviewDiff Compare(ProfileReviewInput before, ProfileReviewInput after, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var providerChanged = before.ProviderYaml != after.ProviderYaml;
        var basis = new ProfileReviewDiff(before.Id, before.Name, before.Nodes.Length, after.Nodes.Length,
            false, false, [], [], [], before.Source != after.Source, before.Name != after.Name, false,
            providerChanged, before.Payload != after.Payload);
        if (before.Id != after.Id || !Ids(before.Nodes, token, out var oldById) || !Ids(after.Nodes, token, out var newById))
            return basis;
        ProfileReviewNode Label(ProxyNode node) => new(node.Id, node.Name);
        var added = after.Nodes.Where(node => !oldById.ContainsKey(node.Id)).Select(Label).ToArray();
        var removed = before.Nodes.Where(node => !newById.ContainsKey(node.Id)).Select(Label).ToArray();
        var retained = after.Nodes.Where(node => oldById.ContainsKey(node.Id)).ToArray();
        var reordered = !before.Nodes.Where(node => newById.ContainsKey(node.Id)).Select(node => node.Id)
            .SequenceEqual(retained.Select(node => node.Id), StringComparer.Ordinal);
        basis = basis with { IdentityVerified = true, Added = added, Removed = removed, RetainedOrderChanged = reordered };
        if (retained.Length == 0) return basis with { ConfigurationVerified = true };
        Dictionary<string, YamlMappingNode>? oldMaps = null, newMaps = null;
        if (providerChanged)
        {
            oldMaps = ReadProviders(before, token);
            newMaps = ReadProviders(after, token);
            if (oldMaps is null || newMaps is null) return basis;
        }
        var modified = new List<ProfileReviewNode>();
        foreach (var node in retained)
        {
            token.ThrowIfCancellationRequested();
            var previous = oldById[node.Id];
            bool metadataChanged = previous.Name != node.Name || previous.RawName != node.RawName || previous.Protocol != node.Protocol;
            if (providerChanged)
            {
                var same = SameNode(oldMaps![node.Id], newMaps![node.Id], token);
                if (same is null) return basis; // no invented exact changed count from unverified data
                if (!same.Value || metadataChanged) modified.Add(Label(node));
            }
            else if (metadataChanged) modified.Add(Label(node));
        }
        return basis with { ConfigurationVerified = true, Modified = modified.ToArray() };
    }

    private static bool Ids(IEnumerable<ProxyNode> nodes, CancellationToken token, out Dictionary<string, ProxyNode> index)
    {
        index = new(StringComparer.Ordinal);
        foreach (var node in nodes)
        {
            token.ThrowIfCancellationRequested();
            if (string.IsNullOrWhiteSpace(node.Id) || !index.TryAdd(node.Id, node)) return false;
        }
        return true;
    }

    // Use the real bounded parser on both normalized provider bodies. Bind
    // actual raw name/protocol to exact stable IDs; do not infer by array index
    // or name-only equality. An older malformed stored body remains explicitly
    // unverified so a valid replacement can still be reviewed.
    private static Dictionary<string, YamlMappingNode>? ReadProviders(ProfileReviewInput input, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (string.IsNullOrWhiteSpace(input.ProviderYaml) || Encoding.UTF8.GetByteCount(input.ProviderYaml) > SubscriptionImporter.MaxBytes)
            return null;
        YamlMappingNode root;
        try { root = ClashPayloadParser.Read(input.ProviderYaml); }
        catch (InvalidDataException) { return null; }
        token.ThrowIfCancellationRequested();
        if (root.Children.Count != 1 || ClashPayloadParser.Find(root, "proxies") is not YamlSequenceNode sequence ||
            sequence.Children.Count != input.Nodes.Length) return null;
        var byRaw = new Dictionary<string, ProxyNode>(StringComparer.Ordinal);
        foreach (var node in input.Nodes)
        {
            token.ThrowIfCancellationRequested();
            if (string.IsNullOrEmpty(node.RawName) || !byRaw.TryAdd(node.RawName, node)) return null;
        }
        var mapped = new Dictionary<string, YamlMappingNode>(StringComparer.Ordinal);
        foreach (var row in sequence.Children)
        {
            token.ThrowIfCancellationRequested();
            if (row is not YamlMappingNode map || ClashPayloadParser.Scalar(map, "name") is not { } raw ||
                ClashPayloadParser.Scalar(map, "type") is not { } protocol ||
                !byRaw.TryGetValue(raw, out var node) || protocol.ToLowerInvariant() != node.Protocol ||
                !mapped.TryAdd(node.Id, map)) return null;
        }
        return mapped.Count == input.Nodes.Length ? mapped : null;
    }

    // Conservative comparison of normalized data. Mapping field order does
    // not change a mapping, but sequence order and scalar style/value do.
    // Unknown key shapes fail closed; no raw values escape in the result.
    private static bool? SameNode(YamlNode left, YamlNode right, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (left is YamlScalarNode a && right is YamlScalarNode b)
            return a.Value == b.Value && a.Style == b.Style;
        if (left is YamlSequenceNode x && right is YamlSequenceNode y)
        {
            if (x.Children.Count != y.Children.Count) return false;
            for (int i = 0; i < x.Children.Count; i++)
            {
                var same = SameNode(x.Children[i], y.Children[i], token);
                if (same != true) return same;
            }
            return true;
        }
        if (left is YamlMappingNode m && right is YamlMappingNode n)
        {
            if (m.Children.Count != n.Children.Count) return false;
            var lookup = new Dictionary<string, (YamlScalarNode Key, YamlNode Value)>(StringComparer.Ordinal);
            foreach (var pair in n.Children)
            {
                token.ThrowIfCancellationRequested();
                if (pair.Key is not YamlScalarNode { Value: { } name } key || !lookup.TryAdd(name, (key, pair.Value))) return null;
            }
            var seen = new HashSet<string>(StringComparer.Ordinal);
            foreach (var pair in m.Children)
            {
                token.ThrowIfCancellationRequested();
                if (pair.Key is not YamlScalarNode { Value: { } name } key || !seen.Add(name)) return null;
                if (!lookup.TryGetValue(name, out var other) || key.Style != other.Key.Style) return false;
                var same = SameNode(pair.Value, other.Value, token);
                if (same != true) return same;
            }
            return true;
        }
        return left.GetType() == right.GetType() ? null : false;
    }

    private const int SmallLibrary = 8;

    /// <summary>Whether an automatic update may replace the subscription: nothing in use disappears and the size stays plausible.</summary>
    internal bool AppliesByItself(ProfileReviewImpact impact) => IdentityVerified && !SourceChanged && !NameChanged && AfterCount > 0 &&
        impact is { RemovedRules: 0, FixedRemoved: false, EntryRemoved: false } &&
        (BeforeCount < SmallLibrary || AfterCount * 2L >= BeforeCount && AfterCount <= BeforeCount * 4L);

    internal ProfileReviewImpact Impact(IEnumerable<WindowsAppRoute> routes, string? exitProfile, string? exitNode,
        string? entryProfile, string? entryNode)
    {
        var removed = Removed.Select(n => n.Id).ToHashSet(StringComparer.Ordinal);
        var modified = Modified.Select(n => n.Id).ToHashSet(StringComparer.Ordinal);
        int lost = 0, changed = 0, automatic = 0;
        // Mapping-order-only changes with identical comparable node fields
        // do not by themselves suggest a different automatic path.
        bool mayAffectAutomatic = ProviderChanged && (!IdentityVerified || !ConfigurationVerified ||
            Added.Length > 0 || Removed.Length > 0 || Modified.Length > 0 || RetainedOrderChanged);
        foreach (var route in routes)
        {
            var target = route.Target;
            if (target.SubscriptionId != ProfileId) continue;
            if (target.NodeId is { } id)
            {
                if (removed.Contains(id)) lost++;
                else if (modified.Contains(id)) changed++;
            }
            else if (target.Kind == RouteKind.Automatic && mayAffectAutomatic) automatic++;
        }
        return new(lost, changed, automatic, exitProfile == ProfileId && exitNode is not null && removed.Contains(exitNode),
            exitProfile == ProfileId && exitNode is not null && modified.Contains(exitNode),
            entryProfile == ProfileId && entryNode is not null && removed.Contains(entryNode),
            entryProfile == ProfileId && entryNode is not null && modified.Contains(entryNode));
    }

    internal string Describe(ProfileReviewImpact impact, string language)
    {
        string T(string key) => L.Translate(key, language);
        var text = new StringBuilder(BeforeName).AppendLine().Append(BeforeCount).Append(" → ").Append(AfterCount).AppendLine();
        void List(string key, ProfileReviewNode[] nodes, string sign)
        {
            text.Append(T(key)).Append(": ").Append(nodes.Length).AppendLine()
                .AppendLine(string.Join("\n", nodes.Take(40).Select(node => sign + " " + node.Name)));
        }
        if (IdentityVerified)
        {
            // Retain the existing addition/removal/affected-route summaries.
            List("新增节点", Added, "+");
            List("移除节点", Removed, "−");
            text.Append(T("引用已移除节点的应用规则")).Append(": ").Append(impact.RemovedRules).AppendLine();
            if (ConfigurationVerified)
            {
                List("保留节点配置或显示信息有变化", Modified, "~");
                text.Append(T("引用这些保留节点的应用规则")).Append(": ").Append(impact.ModifiedRules).AppendLine();
            }
            else text.AppendLine(T("无法逐节点核对保留节点的配置，修改数量及相关规则影响未确认。"));
        }
        else text.AppendLine(T("无法核对新旧节点标识，增删及规则影响未确认。"));
        if (ProviderChanged && impact.AutomaticRules > 0)
            text.Append(T("可能受影响的自动选择规则")).Append(": ").Append(impact.AutomaticRules).AppendLine();
        if (SourceChanged) text.AppendLine(T("订阅来源已变更（不显示链接）。"));
        if (NameChanged) text.AppendLine(T("订阅名称已变更。"));
        if (RetainedOrderChanged) text.AppendLine(T("保留节点的顺序已变更。"));
        if (ProviderChanged && IdentityVerified && ConfigurationVerified && Added.Length + Removed.Length + Modified.Length == 0 && !RetainedOrderChanged)
            text.AppendLine(T("配置文本已变更；可比较的节点字段未发现变化。"));
        if (PayloadChanged && !ProviderChanged) text.AppendLine(T("订阅存储内容已变更；节点配置文本未变。"));
        text.AppendLine(T("仅列出前 40 个变化名称。确认后保存，当前连接仍使用旧配置，重新连接后生效。"));
        if (impact.FixedRemoved) text.AppendLine(T("原固定节点已移除，请重新选择；不会自动切换出口"));
        if (impact.FixedModified) text.AppendLine(T("已选固定出口的配置或显示信息有变化，重新连接后生效。"));
        if (impact.EntryRemoved) text.AppendLine(T("已选入口节点已移除，请重新选择后再连接。"));
        if (impact.EntryModified) text.AppendLine(T("已选入口节点的配置或显示信息有变化，重新连接后生效。"));
        return text.ToString();
    }
}
