using System.Text;
using System.Text.Json;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core;

/// <summary>
/// The link that other clients understand for one node. Every link is read back first: a node with a setting that
/// links cannot carry gets none, instead of one that silently connects differently.
/// </summary>
internal static class ShareLinkWriter
{
    // Local tuning that does not change what the server sees.
    private static readonly HashSet<string> Incidental = new(StringComparer.Ordinal) { "name", "tfo", "mptcp", "ip-version", "udp" };

    /// <summary>Null when no link describes the node completely.</summary>
    internal static string? Write(SubscriptionRecord record, ProxyNode node)
    {
        var root = ClashPayloadParser.Read(record.ProviderYaml);
        var map = (ClashPayloadParser.Find(root, "proxies") as YamlSequenceNode)?.Children.OfType<YamlMappingNode>()
            .FirstOrDefault(item => ClashPayloadParser.Scalar(item, "name") == node.RawName);
        return map is null ? null : Write(map, node.Name);
    }

    internal static string? Write(YamlMappingNode node, string name)
    {
        if (Compose(node) is not { } body) return null;
        var link = body + "#" + Escape(name);
        var (nodes, skipped) = NodeScreen.Clean(ShareLinkReader.Read(link).Nodes.Children);
        return skipped.Count == 0 && nodes.Children is [YamlMappingNode copy] && Flatten(node).SetEquals(Flatten(copy)) ? link : null;
    }

    private static string? Compose(YamlMappingNode node)
    {
        string? Text(params string[] path) => Read(node, path);
        var server = Text("server");
        if (server is null || Text("port") is not { } port) return null;
        var address = (server.Contains(':') ? $"[{server}]" : server) + ":" + port;
        var query = new List<(string Key, string? Value)>();
        if (Text("udp") == "false") query.Add(("udp", "0"));

        void Tls(bool stated)
        {
            var reality = Text("reality-opts", "public-key");
            if (stated) query.Add(("security", reality is not null ? "reality" : Text("tls") == "true" ? "tls" : null));
            query.AddRange([("sni", Text("servername") ?? Text("sni")), ("alpn", Join(node, "alpn")), ("fp", Text("client-fingerprint")),
                ("insecure", Text("skip-cert-verify") == "true" ? "1" : null), ("pcs", Text("fingerprint")),
                ("pbk", reality), ("sid", Text("reality-opts", "short-id")), ("ech", Text("ech-opts", "config"))]);
        }
        void Transport()
        {
            var network = Text("network");
            switch (network)
            {
                case "ws":
                    query.AddRange([("type", Text("ws-opts", "v2ray-http-upgrade") == "true" ? "httpupgrade" : "ws"),
                        ("host", Text("ws-opts", "headers", "Host")), ("path", Text("ws-opts", "path")),
                        ("ed", Text("ws-opts", "max-early-data")), ("eh", Text("ws-opts", "early-data-header-name"))]);
                    break;
                case "grpc": query.AddRange([("type", "grpc"), ("serviceName", Text("grpc-opts", "grpc-service-name"))]); break;
                case "h2": query.AddRange([("type", "http"), ("host", Join(node, "h2-opts", "host")), ("path", Text("h2-opts", "path"))]); break;
                case "xhttp": query.AddRange([("type", "xhttp"), ("host", Text("xhttp-opts", "host")), ("path", Text("xhttp-opts", "path")), ("mode", Text("xhttp-opts", "mode"))]); break;
                case "http": query.AddRange([("type", "tcp"), ("headerType", "http"), ("host", Join(node, "http-opts", "headers", "Host")), ("path", Join(node, "http-opts", "path"))]); break;
                case null or "tcp": break;
                default: query.Add(("type", network)); break;
            }
        }
        string Link(string scheme, string login) => $"{scheme}://{(login.Length > 0 ? login + "@" : "")}{address}" +
            (query.Any(item => item.Value is not null) ? "?" + string.Join("&", query.Where(item => item.Value is not null).Select(item => item.Key + "=" + Escape(item.Value!))) : "");
        static string Pair(string? user, string? password) => user is null && password is null ? "" : Escape(user ?? "") + (password is null ? "" : ":" + Escape(password));

        switch (Text("type")?.ToLowerInvariant())
        {
            case "ss":
                if (Plugin(node) is { } plugin) query.Add(("plugin", plugin));
                if (Text("udp-over-tcp") == "true") query.Add(("uot", "1"));
                return Link("ss", Convert.ToBase64String(Encoding.UTF8.GetBytes($"{Text("cipher")}:{Text("password")}")).TrimEnd('=').Replace('+', '-').Replace('/', '_'));
            case "trojan": Tls(false); if (Text("reality-opts", "public-key") is not null) query.Add(("security", "reality")); Transport(); return Link("trojan", Escape(Text("password") ?? ""));
            case "anytls": Tls(false); return Link("anytls", Escape(Text("password") ?? ""));
            case "vless":
                query.AddRange([("encryption", Text("encryption") ?? "none"), ("flow", Text("flow")), ("packetEncoding", Text("packet-encoding"))]);
                Tls(true); Transport(); return Link("vless", Escape(Text("uuid") ?? ""));
            case "vmess" when Text("alterId") is null or "0":
                query.AddRange([("encryption", Text("cipher")), ("packetEncoding", Text("packet-encoding"))]);
                Tls(true); Transport(); return Link("vmess", Escape(Text("uuid") ?? ""));
            case "hysteria2":
                query.AddRange([("obfs", Text("obfs")), ("obfs-password", Text("obfs-password")), ("up", Text("up")), ("down", Text("down")), ("mport", Text("ports")), ("hop-interval", Text("hop-interval"))]);
                Tls(false); return Link("hysteria2", Escape(Text("password") ?? ""));
            case "tuic" when Text("uuid") is not null:
                query.AddRange([("congestion_control", Text("congestion-controller")), ("udp_relay_mode", Text("udp-relay-mode")),
                    ("disable_sni", Text("disable-sni") == "true" ? "1" : null), ("reduce_rtt", Text("reduce-rtt") == "true" ? "1" : null)]);
                Tls(false); return Link("tuic", Pair(Text("uuid"), Text("password")));
            case "socks5" when Text("tls") != "true": return Link("socks5", Pair(Text("username"), Text("password")));
            case "http": var secure = Text("tls") == "true"; if (secure) Tls(false); return Link(secure ? "https" : "http", Pair(Text("username"), Text("password")));
            default: return null;
        }
    }

    private static string? Plugin(YamlMappingNode node)
    {
        string? Option(string key) => Read(node, "plugin-opts", key);
        return Read(node, "plugin") switch
        {
            null => null,
            "obfs" => $"obfs-local;obfs={Option("mode")}" + (Option("host") is { } host ? ";obfs-host=" + host : ""),
            "v2ray-plugin" => "v2ray-plugin;mode=" + Option("mode") + (Option("tls") == "true" ? ";tls" : "") +
                (Option("host") is { } host ? ";host=" + host : "") + (Option("path") is { } path ? ";path=" + path : ""),
            _ => "unsupported",
        };
    }

    private static YamlNode? Find(YamlNode? node, IEnumerable<string> path)
    {
        foreach (var key in path) node = node is YamlMappingNode map ? ClashPayloadParser.Find(map, key) : null;
        return node;
    }

    private static string? Read(YamlNode node, params string[] path) =>
        Find(node, path) is YamlScalarNode { Value: { Length: > 0 } value } scalar && !(scalar.Style == YamlDotNet.Core.ScalarStyle.Plain && value is "null" or "~")
            ? value is "True" or "TRUE" or "False" or "FALSE" ? value.ToLowerInvariant() : value : null;

    private static string? Join(YamlNode node, params string[] path) => Find(node, path) is YamlSequenceNode list
        ? string.Join(",", list.Children.OfType<YamlScalarNode>().Select(item => item.Value)) : Read(node, path);

    private static string Escape(string value) => Uri.EscapeDataString(value);

    private static HashSet<string> Flatten(YamlMappingNode node)
    {
        var fields = new HashSet<string>(StringComparer.Ordinal);
        Add("", node);
        if (fields.Contains("udp=false")) fields.Add("no-udp");
        fields.RemoveWhere(field => Incidental.Contains(field.Before('=')) || field.EndsWith("=false", StringComparison.Ordinal) ||
            field is "network=tcp" or "alterId=0");
        return fields;

        void Add(string path, YamlNode value)
        {
            switch (value)
            {
                case YamlMappingNode map:
                    foreach (var (key, child) in map.Children) Add(path.Length == 0 ? key.ToString() : path + "/" + key, child);
                    break;
                case YamlSequenceNode list: fields.Add(path + "=" + JsonSerializer.Serialize(list.Children.Select(item => item.ToString()))); break;
                case YamlScalarNode { Value: { Length: > 0 } text }:
                    fields.Add(path + "=" + (text.ToLowerInvariant() is "true" or "false" ? text.ToLowerInvariant() : text));
                    break;
            }
        }
    }
}
