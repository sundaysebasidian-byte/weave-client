using System.Text.RegularExpressions;
using YamlDotNet.Core;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

/// <summary>
/// What a <c>proxy-providers</c> entry does to its nodes, applied once at import in the core's order:
/// filters, then fixed values, then renaming. Afterwards the nodes no longer depend on the provider.
/// </summary>
internal sealed class ProviderRules
{
    private static readonly string[] ValueOverrides =
        ["tfo", "mptcp", "udp", "udp-over-tcp", "up", "down", "dialer-proxy", "skip-cert-verify", "name-cert-verify", "ip-version"];

    private readonly List<Regex> _filters, _excludes;
    private readonly HashSet<string> _excludedTypes;
    private readonly List<(string Key, YamlNode Value)> _values = [];
    private readonly List<(Regex Pattern, string Target)> _renames = [];
    private readonly string _prefix = "", _suffix = "";
    /// <summary>Sent only to the provider's own host.</summary>
    internal IReadOnlyList<(string Name, string Value)> Headers { get; }

    internal ProviderRules(YamlMappingNode provider)
    {
        _filters = Patterns(ClashPayloadParser.Scalar(provider, "filter"));
        _excludes = Patterns(ClashPayloadParser.Scalar(provider, "exclude-filter"));
        _excludedTypes = (ClashPayloadParser.Scalar(provider, "exclude-type") ?? "").Split('|', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries)
            .Select(type => type.ToLowerInvariant()).ToHashSet(StringComparer.Ordinal);
        Headers = (ClashPayloadParser.Find(provider, "header") as YamlMappingNode)?.Children
            .SelectMany(pair => (pair.Value is YamlSequenceNode list ? list.Children : [pair.Value]).OfType<YamlScalarNode>()
                .Select(value => ((pair.Key as YamlScalarNode)?.Value ?? "", value.Value ?? ""))).ToList() ?? [];
        if (ClashPayloadParser.Scalar(provider, "dialer-proxy").NullIfBlank() is { } dialer) _values.Add(("dialer-proxy", new YamlScalarNode(dialer)));
        if (ClashPayloadParser.Find(provider, "override") is not YamlMappingNode changes) return;
        if (ClashPayloadParser.Find(changes, "override-expr") is not null)
            throw new InvalidDataException(L.T("节点提供器包含不支持的覆盖方式，请导出完整节点配置后导入"));
        foreach (var key in ValueOverrides) if (ClashPayloadParser.Find(changes, key) is { } value) _values.Add((key, value));
        _prefix = ClashPayloadParser.Scalar(changes, "additional-prefix") ?? "";
        _suffix = ClashPayloadParser.Scalar(changes, "additional-suffix") ?? "";
        if (ClashPayloadParser.Find(changes, "proxy-name") is YamlSequenceNode renames)
            foreach (var row in renames.Children.OfType<YamlMappingNode>())
                foreach (var pattern in Patterns(ClashPayloadParser.Scalar(row, "pattern"), split: false))
                    _renames.Add((pattern, ClashPayloadParser.Scalar(row, "target") ?? ""));
    }

    internal IEnumerable<YamlNode> Apply(IEnumerable<YamlNode> nodes)
    {
        try
        {
            var candidates = nodes.Where(node => node is not YamlMappingNode map || !(
                _excludedTypes.Contains((ClashPayloadParser.Scalar(map, "type") ?? "").ToLowerInvariant()) ||
                _excludes.Any(pattern => pattern.IsMatch(ClashPayloadParser.Scalar(map, "name") ?? "")))).ToList();
            // The order of several filters decides the order of the nodes.
            var selected = _filters.Count == 0 ? candidates : _filters.SelectMany(filter => candidates.Where(node =>
                node is YamlMappingNode map && filter.IsMatch(ClashPayloadParser.Scalar(map, "name") ?? ""))).Distinct().ToList();
            foreach (var node in selected.OfType<YamlMappingNode>())
            {
                foreach (var (key, value) in _values) node.Children[new YamlScalarNode(key)] = value;
                if (_renames.Count == 0 && _prefix.Length == 0 && _suffix.Length == 0 || ClashPayloadParser.Scalar(node, "name") is not { } name) continue;
                foreach (var (pattern, target) in _renames) name = pattern.Replace(name, target);
                node.Children[new YamlScalarNode("name")] = new YamlScalarNode(_prefix + name + _suffix) { Style = ScalarStyle.DoubleQuoted };
            }
            return selected;
        }
        catch (RegexMatchTimeoutException) { throw InvalidPattern(); }
    }

    // The expressions come from the provider; stop one that would backtrack for minutes. The core uses the same syntax.
    private static List<Regex> Patterns(string? text, bool split = true)
    {
        if (string.IsNullOrEmpty(text)) return [];
        try
        {
            return (split ? text.Split('`') : [text]).Select(pattern =>
                new Regex(pattern, RegexOptions.CultureInvariant, TimeSpan.FromMilliseconds(250))).ToList();
        }
        catch (ArgumentException) { throw InvalidPattern(); }
    }

    private static InvalidDataException InvalidPattern() => new(L.T("节点提供器的过滤条件无法使用，请导出完整节点配置后导入"));
}
