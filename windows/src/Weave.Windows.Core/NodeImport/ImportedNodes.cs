using System.Globalization;
using YamlDotNet.Core;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

/// <summary>Why one entry of a subscription was left out.</summary>
internal enum SkipReason
{
    /// <summary>The entry cannot be read as a node at all.</summary>
    Malformed,
    /// <summary>A protocol that neither the importer nor the bundled core knows.</summary>
    Protocol,
    /// <summary>A server, port, password or similar is missing or unusable.</summary>
    Incomplete,
    /// <summary>Known protocol, but it cannot connect without an option that is not available.</summary>
    Option,
    /// <summary>The user does not want to see it.</summary>
    Hidden,
    /// <summary>A node collection that could not be downloaded or read.</summary>
    Unreachable,
}

/// <summary><paramref name="Name"/> is the provider's label, or null when none could be read. Never raw text: it could hold a password.</summary>
internal sealed record SkippedNode(string? Name, SkipReason Reason)
{
    internal string ReasonText => L.T(Reason switch
    {
        SkipReason.Protocol => "协议不受支持",
        SkipReason.Incomplete => "缺少必要字段",
        SkipReason.Option => "含不受支持的选项",
        SkipReason.Hidden => "按设置隐藏",
        SkipReason.Unreachable => "节点集合下载失败",
        _ => "格式无效",
    });

    /// <summary>Empty when nothing was skipped.</summary>
    internal static string Describe(IReadOnlyList<SkippedNode> skipped) => skipped.Count == 0 ? "" : L.F(
        $"跳过 {skipped.Count} 个节点：{string.Join(L.T("、"), skipped.GroupBy(item => item.ReasonText).OrderByDescending(group => group.Count()).Select(group => $"{group.Key} {group.Count()}"))}");

    internal static InvalidDataException Failure(IReadOnlyList<SkippedNode> skipped) => new(skipped.Count == 0
        ? L.T("未识别到受支持的节点或配置")
        : L.F($"没有可用的节点：{skipped.Count} 个节点{skipped.GroupBy(item => item.ReasonText).MaxBy(group => group.Count())!.Key}"));
}

/// <summary>One entry cannot be used. Readers record it and carry on with the rest of the subscription.</summary>
internal sealed class NodeRejectedException(SkipReason reason) : Exception
{
    internal SkipReason Reason { get; } = reason;
}

internal sealed class NodeCollector
{
    internal YamlSequenceNode Nodes { get; } = new();
    internal List<SkippedNode> Skipped { get; } = [];

    internal void Collect(string? name, Func<IEnumerable<NodeBuilder>> convert)
    {
        try { foreach (var node in convert().Select(node => node.ToYaml()).ToList()) Nodes.Add(node); }
        catch (NodeRejectedException rejected) { Skip(name, rejected.Reason); }
    }

    internal void Collect(string? name, Func<NodeBuilder> convert) => Collect(name, () => new[] { convert() });

    internal void Skip(string? name, SkipReason reason)
    {
        var label = name is null ? "" : ImportValues.Readable(name).Trim();
        Skipped.Add(new(label.Length == 0 ? null : label.Length > 80 ? label[..80] : label, reason));
    }
}

/// <summary>
/// What the bundled core accepts for each outbound type that Weave writes itself. The core ignores a
/// misspelled key without a warning, so this table is the only place that knows its spellings.
/// </summary>
internal sealed record CoreProtocol(string Type, string? ServerNameKey = null, bool OptionalTls = false, bool UdpSwitch = false,
    bool ClientFingerprint = false, bool Reality = false, params TransportKind[] Transports)
{
    internal static readonly CoreProtocol Shadowsocks = new("ss", UdpSwitch: true, ClientFingerprint: true);
    internal static readonly CoreProtocol ShadowsocksR = new("ssr", UdpSwitch: true);
    internal static readonly CoreProtocol Socks5 = new("socks5", OptionalTls: true);
    internal static readonly CoreProtocol Http = new("http", "sni", OptionalTls: true);
    internal static readonly CoreProtocol Vmess = new("vmess", "servername", true, true, true, true,
        TransportKind.Http, TransportKind.H2, TransportKind.WebSocket, TransportKind.HttpUpgrade, TransportKind.Grpc, TransportKind.Kcp);
    internal static readonly CoreProtocol Vless = new("vless", "servername", true, true, true, true,
        TransportKind.Http, TransportKind.H2, TransportKind.WebSocket, TransportKind.HttpUpgrade, TransportKind.Grpc, TransportKind.Xhttp);
    internal static readonly CoreProtocol Trojan = new("trojan", "sni", false, true, true, true,
        TransportKind.WebSocket, TransportKind.HttpUpgrade, TransportKind.Grpc);
    internal static readonly CoreProtocol AnyTls = new("anytls", "sni", UdpSwitch: true, ClientFingerprint: true);
    internal static readonly CoreProtocol Hysteria = new("hysteria", "sni");
    internal static readonly CoreProtocol Hysteria2 = new("hysteria2", "sni");
    internal static readonly CoreProtocol Tuic = new("tuic", "sni");
    internal static readonly CoreProtocol WireGuard = new("wireguard", UdpSwitch: true);
    internal static readonly CoreProtocol Snell = new("snell");
    internal static readonly CoreProtocol Mieru = new("mieru", UdpSwitch: true);
    internal static readonly CoreProtocol Ssh = new("ssh");

    /// <summary>Any other transport is not an error for the core: it silently connects with plain TCP.</summary>
    internal bool Carries(TransportKind kind) => kind == TransportKind.Tcp || Transports.Contains(kind);
}

/// <summary>One core outbound being built. Blank settings are left out, so the core applies its default.</summary>
internal sealed class NodeBuilder
{
    private readonly List<string> _order = [];
    private readonly Dictionary<string, object> _values = new(StringComparer.Ordinal);
    internal CoreProtocol Protocol { get; }

    internal NodeBuilder(string name, CoreProtocol protocol)
    {
        Protocol = protocol;
        this["name"] = ImportValues.Readable(name).Trim().NullIfBlank() ?? L.F($"{protocol.Type} 节点");
        this["type"] = protocol.Type;
    }

    internal object? this[string key]
    {
        get => _values.GetValueOrDefault(key);
        set
        {
            if (Clean(value) is not { } clean) return;
            if (!_values.ContainsKey(key)) _order.Add(key);
            _values[key] = clean;
        }
    }

    internal void Remove(string key) { if (_values.Remove(key)) _order.Remove(key); }

    internal static NodeRejectedException Reject(SkipReason reason) => new(reason);

    internal void Endpoint(string? server, int? port)
    {
        var host = server?.Trim() ?? "";
        if (host.StartsWith('[') && host.EndsWith(']')) host = host[1..^1];
        if (host.Length is 0 or > 253 || host.Any(char.IsWhiteSpace) || port is not (>= 1 and <= 65535)) throw Reject(SkipReason.Incomplete);
        if (!host.All(char.IsAscii))
        {
            try { host = new IdnMapping().GetAscii(host); }
            catch (ArgumentException) { throw Reject(SkipReason.Incomplete); }
        }
        this["server"] = host;
        this["port"] = port;
    }

    /// <summary>Adds a setting without which the protocol cannot authenticate.</summary>
    internal void Require(string key, string? value)
    {
        if (string.IsNullOrWhiteSpace(value)) throw Reject(SkipReason.Incomplete);
        // Never let the cleanup below repair a damaged credential into a different one.
        if (value.Contains('\uFFFD') || !value.Contains("-----BEGIN ", StringComparison.Ordinal) && value.Any(char.IsControl)) throw Reject(SkipReason.Malformed);
        this[key] = value;
    }

    internal YamlMappingNode ToYaml()
    {
        if (Protocol.UdpSwitch && !_values.ContainsKey("udp")) this["udp"] = true;
        var node = new YamlMappingNode();
        foreach (var key in _order) node.Add(key, ImportYaml.Write(_values[key]));
        return node;
    }

    private static object? Clean(object? value)
    {
        switch (value)
        {
            case null: return null;
            case string text:
                // Certificates and keys are the only values whose line breaks carry meaning.
                var clean = text.Contains("-----BEGIN ", StringComparison.Ordinal)
                    ? string.Join('\n', text.Split('\n').Select(ImportValues.Readable)) : ImportValues.Readable(text);
                return clean.NullIfBlank();
            case Fields map:
                var fields = new Dictionary<string, object?>();
                foreach (var (key, child) in map) if (Clean(child) is { } item) fields[key] = item;
                return fields.Count == 0 ? null : fields;
            case System.Collections.IEnumerable list:
                var items = list.Cast<object?>().Select(Clean).Where(item => item is not null).ToList();
                return items.Count == 0 ? null : items;
            default: return value;
        }
    }
}

internal static class ImportYaml
{
    internal static YamlNode Write(object value) => value switch
    {
        string text => new YamlScalarNode(text) { Style = ScalarStyle.DoubleQuoted },
        bool flag => new YamlScalarNode(flag ? "true" : "false") { Style = ScalarStyle.Plain },
        Fields map => new YamlMappingNode(map.Select(pair => new KeyValuePair<YamlNode, YamlNode>(new YamlScalarNode(pair.Key), Write(pair.Value!)))),
        System.Collections.IEnumerable list => new YamlSequenceNode(list.Cast<object>().Select(Write)),
        IFormattable number => new YamlScalarNode(number.ToString(null, CultureInfo.InvariantCulture)) { Style = ScalarStyle.Plain },
        _ => throw new InvalidOperationException("Unexpected node value"),
    };
}
