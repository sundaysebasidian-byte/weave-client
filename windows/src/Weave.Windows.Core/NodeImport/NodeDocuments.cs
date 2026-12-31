using YamlDotNet.Core;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

/// <summary>
/// Recognizes text that is not a Clash configuration and turns it into nodes in the core's own format.
/// Readers only see plain text: Base64 envelopes and byte order marks are removed first.
/// </summary>
internal static class NodeDocuments
{
    // Some panels encode an already encoded list.
    private const int MaxEnvelopes = 2;

    /// <summary>Either a Clash document to read as YAML, or the nodes of another format.</summary>
    internal static (string? Clash, NodeCollector? Nodes) Read(string payload)
    {
        var text = Clean(payload);
        for (var envelope = 0; ; envelope++)
        {
            RejectWebPage(text);
            if (ReadPlain(text) is { } nodes) return (null, nodes);
            if (LooksLikeClash(text)) return (text, null);
            if (envelope == MaxEnvelopes || ImportValues.DecodeBase64(text) is not { } decoded)
                throw new InvalidDataException(L.T("未识别到受支持的节点或配置"));
            text = Clean(decoded);
        }
    }

    private static NodeCollector? ReadPlain(string text)
    {
        if (WireGuardConfReader.Matches(text)) return WireGuardConfReader.Read(text);
        if (text.StartsWith('{') || text.StartsWith('[') || text.StartsWith("//", StringComparison.Ordinal) || text.StartsWith("/*", StringComparison.Ordinal))
        {
            var root = ImportValues.ParseJson(text);
            var objects = root is Fields single ? [single] : root is List<object?> list ? list.OfType<Fields>().ToList() : [];
            // JSON is also YAML, so a Clash configuration in JSON stays with the Clash reader.
            if (objects.Any(item => item.ContainsKey("proxies") || item.ContainsKey("proxy-providers"))) return null;
            if (objects.FirstOrDefault(SingBoxReader.Matches) is { } singBox) return SingBoxReader.Read(singBox);
            if (objects.Any(XrayReader.Matches)) return XrayReader.Read(objects.Where(XrayReader.Matches));
            if (Sip008Reader.Servers(root) is { } servers) return Sip008Reader.Read(servers);
        }
        // A Clash document can contain links in comments or addresses, a list never contains this key.
        return !LooksLikeClash(text) && ShareLinkReader.LooksLikeList(text) ? ShareLinkReader.Read(text) : null;
    }

    private static bool LooksLikeClash(string text) => text.StartsWith('{') || text.Split('\n').Any(line =>
        line.TrimStart().TrimStart('"', '\'') is var start &&
        (start.StartsWith("proxies", StringComparison.Ordinal) || start.StartsWith("proxy-providers", StringComparison.Ordinal)));

    private static void RejectWebPage(string text)
    {
        if (!text.StartsWith('<')) return;
        var start = text[..Math.Min(512, text.Length)];
        if (start.StartsWith("<!doctype html", StringComparison.OrdinalIgnoreCase) || start.Contains("<html", StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException(L.T("订阅地址返回的是网页，不是节点配置；请复制完整的订阅链接"));
    }

    private static string Clean(string text) => text.Trim().TrimStart('\uFEFF').TrimStart();
}

/// <summary>
/// Turns imported entries into nodes this build can run: names become unique, options the core would
/// ignore are dropped, and an entry that cannot work is left out with its reason instead of failing the rest.
/// </summary>
internal static class NodeScreen
{
    internal static (YamlSequenceNode Nodes, List<SkippedNode> Skipped) Clean(IEnumerable<YamlNode> entries, IEnumerable<SkippedNode>? skipped = null)
    {
        var result = new YamlSequenceNode();
        var rejected = skipped?.ToList() ?? [];
        var rows = new List<(YamlMappingNode Node, string Name)>();
        foreach (var entry in entries)
        {
            if (entry is not YamlMappingNode node) { rejected.Add(new(null, SkipReason.Malformed)); continue; }
            var name = ClashPayloadParser.Scalar(node, "name").NullIfBlank();
            var label = name is null ? null : ImportValues.Readable(name).Trim().NullIfBlank();
            if (label?.Length > 80) label = label[..80];
            if (name is null || ClashPayloadParser.Scalar(node, "type").NullIfBlank() is not { } type) { rejected.Add(new(label, SkipReason.Incomplete)); continue; }
            var lower = type.Trim().ToLowerInvariant(); // the core matches types with their exact case
            if (lower != type) node.Children[new YamlScalarNode("type")] = new YamlScalarNode(lower);
            if (ProxyProviderSecurity.Prune(node) is { } reason) { rejected.Add(new(label, reason)); continue; }
            rows.Add((node, name));
        }
        // The core finds nodes by name and silently drops every later node with a name it already has.
        // The first keeps its name, so a saved choice still means the same node.
        var written = rows.Select(row => row.Name).ToHashSet(StringComparer.Ordinal);
        var seen = new HashSet<string>(StringComparer.Ordinal);
        foreach (var (node, name) in rows)
        {
            if (!seen.Add(name))
            {
                var number = 2;
                while (!written.Add($"{name} ({number})")) number++;
                node.Children[new YamlScalarNode("name")] = new YamlScalarNode($"{name} ({number})") { Style = ScalarStyle.DoubleQuoted };
            }
            result.Add(node);
        }
        return (result, rejected);
    }
}
