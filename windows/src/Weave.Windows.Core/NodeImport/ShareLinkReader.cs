using System.Text.RegularExpressions;

namespace Weave.Windows.Core;

/// <summary>Lists of share links, one per line. <see cref="Converters"/> is the complete list of understood schemes.</summary>
internal static partial class ShareLinkReader
{
    private static readonly Dictionary<string, Func<ShareLink, IEnumerable<NodeBuilder>>> Converters = new(StringComparer.Ordinal)
    {
        ["ss"] = One(Shadowsocks), ["ssr"] = One(ShadowsocksR), ["vmess"] = One(Vmess), ["vless"] = One(Vless),
        ["trojan"] = One(Trojan), ["trojan-go"] = One(Trojan), ["anytls"] = One(AnyTls),
        ["hysteria"] = One(Hysteria), ["hy"] = One(Hysteria), ["hysteria2"] = One(Hysteria2), ["hy2"] = One(Hysteria2),
        ["tuic"] = One(Tuic), ["wireguard"] = One(WireGuard), ["wg"] = One(WireGuard),
        ["socks"] = One(Socks), ["socks5"] = One(Socks), ["socks5h"] = One(Socks), ["http"] = One(Http), ["https"] = One(Http),
        ["snell"] = One(Snell), ["ssh"] = One(Ssh), ["mierus"] = Mieru,
    };
    private static Func<ShareLink, IEnumerable<NodeBuilder>> One(Func<ShareLink, NodeBuilder> convert) => link => [convert(link)];

    // A web address is far more often a subscription than a node, unless it carries a login or a label.
    private static bool Announces(string line) => ShareLink.SchemeOf(line) is { } scheme && Converters.ContainsKey(scheme) &&
        (scheme is not ("http" or "https") || ShareLink.Parse(line) is { } link && link.PortText is not null && (link.UserInfo is not null || link.Label.Length > 0));

    [GeneratedRegex(@"\s+(?=[A-Za-z][A-Za-z0-9-]{1,10}://)")]
    private static partial Regex InnerLink();
    [GeneratedRegex("^(?:STATUS|REMARKS|MAX|EXPIRE|GROUP)=", RegexOptions.IgnoreCase)]
    private static partial Regex Metadata();

    internal static bool LooksLikeList(string text) => text.Contains("://", StringComparison.Ordinal) &&
        text.Split('\n').Any(line => Announces(line.Trim()));

    internal static NodeCollector Read(string text)
    {
        var collector = new NodeCollector();
        foreach (var raw in text.Split('\n', '\r'))
        {
            var line = raw.Trim().TrimStart('\uFEFF');
            // Comments, separators and the panel's own status lines are not nodes.
            if (line.Length == 0 || line[0] is '#' or ';' || line.StartsWith("//", StringComparison.Ordinal) || Metadata().IsMatch(line)) continue;
            foreach (var part in InnerLink().Split(line)) Collect(part.Trim(), collector);
        }
        return collector;
    }

    private static void Collect(string line, NodeCollector collector)
    {
        if (line.Length > 32 * 1024 || ShareLink.Parse(line) is not { } link) { collector.Skip(null, SkipReason.Malformed); return; }
        if (!Converters.TryGetValue(link.Scheme, out var convert)) { collector.Skip(link.Name, SkipReason.Protocol); return; }
        collector.Collect(link.Name, () =>
        {
            var nodes = convert(link).ToList();
            // Respect an explicit TCP-only export without enabling UDP on any other protocol.
            if (link.Query.Text("udp") == "0") foreach (var node in nodes) if (node.Protocol.UdpSwitch) node["udp"] = false;
            return nodes;
        });
    }

    private static NodeBuilder Node(ShareLink link, CoreProtocol protocol, int? defaultPort = null)
    {
        var node = new NodeBuilder(link.Name, protocol);
        node.Endpoint(link.Host, link.PortText is null ? defaultPort : link.Port);
        return node;
    }

    private static NodeBuilder Shadowsocks(ShareLink link)
    {
        var (host, port) = (link.Host, link.PortText);
        string login;
        if (link.UserInfo is { } user) login = user.Contains(':') ? link.User : ImportValues.DecodeBase64(user) ?? link.User;
        else
        {
            // The form before SIP002 encodes everything, including the address.
            var decoded = ImportValues.DecodeBase64(link.Body.Before('?').TrimEnd('/')) ?? "";
            var at = decoded.LastIndexOf('@');
            if (at < 0) throw NodeBuilder.Reject(SkipReason.Incomplete);
            login = decoded[..at];
            (host, port) = ShareLink.SplitAuthority(decoded[(at + 1)..].TrimEnd('/'));
        }
        var node = new NodeBuilder(link.Name, CoreProtocol.Shadowsocks);
        node.Endpoint(host, ImportValues.AsInt(port));
        ShadowsocksDetails.Credentials(node, login.Before(':', ""), login.After(':'));
        if (link.Query.Flag("uot", "udp-over-tcp")) node["udp-over-tcp"] = true;
        if (link.Query.Text("plugin") is { } plugin) ShadowsocksDetails.Plugin(node, plugin);
        // Shadowrocket puts the same settings into its own Base64 JSON parameter.
        if (link.Query.Text("shadow-tls") is { } encoded)
        {
            var options = Json(ImportValues.DecodeBase64(encoded)) ?? throw NodeBuilder.Reject(SkipReason.Option);
            ShadowsocksDetails.ShadowTls(node, options.Text("host"), options.Text("password"), options.Int("version"));
        }
        return node;
    }

    private static NodeBuilder ShadowsocksR(ShareLink link)
    {
        var decoded = ImportValues.DecodeBase64(link.Body) ?? throw NodeBuilder.Reject(SkipReason.Malformed);
        // The address may be IPv6, so the five fixed fields are counted from the end.
        var parts = decoded.Before('?').TrimEnd('/').Split(':');
        if (parts.Length < 6) throw NodeBuilder.Reject(SkipReason.Incomplete);
        var last = parts[^5..];
        // The format Base64-encodes every query value; keep a plain value written by a lax generator.
        Fields query = ShareLink.ReadQuery(decoded.After('?'), value =>
        {
            var plain = ImportValues.PercentDecode(value, form: true);
            return ImportValues.DecodeBase64(plain.Replace(' ', '+')) ?? plain;
        });
        var node = new NodeBuilder(link.Label.NullIfBlank() ?? query.Text("remarks") ?? link.Name, CoreProtocol.ShadowsocksR);
        node.Endpoint(string.Join(':', parts[..^5]), ImportValues.AsInt(last[0]));
        node["protocol"] = last[1];
        node["cipher"] = ShadowsocksDetails.Cipher(last[2]);
        node["obfs"] = last[3];
        node.Require("password", ImportValues.DecodeBase64(last[4]) ?? last[4]);
        node["protocol-param"] = query.Text("protoparam");
        node["obfs-param"] = query.Text("obfsparam");
        return node;
    }

    private static NodeBuilder Vmess(ShareLink link)
    {
        if (link.UserInfo is not null) return VmessStandard(link);
        // v2rayN: Base64 of a JSON object.
        if (ImportValues.DecodeBase64(link.Body) is { } decoded && decoded.TrimStart().StartsWith('{')) return VmessJson(link, decoded);
        // Shadowrocket: Base64 of cipher:uuid@host:port, options in the query.
        return VmessShadowrocket(link, ImportValues.DecodeBase64(link.Body.Before('?')) ?? throw NodeBuilder.Reject(SkipReason.Malformed));
    }

    private static NodeBuilder VmessJson(ShareLink link, string text)
    {
        var json = Json(text) ?? throw NodeBuilder.Reject(SkipReason.Malformed);
        var node = new NodeBuilder(link.Label.NullIfBlank() ?? json.Text("ps", "remark") ?? link.Name, CoreProtocol.Vmess);
        node.Endpoint(json.Text("add"), json.Int("port"));
        V2RayDetails.VmessUser(node, json.Text("id"), json.Int("aid"), json.Text("scy", "security"));
        if (!TlsSettings.IsOff(json.Text("tls"))) new TlsSettings
        {
            ServerName = json.Text("sni", "peer"), Alpn = json.Strings("alpn"),
            Insecure = json.Flag("allowInsecure", "insecure", "skip-cert-verify"),
            ClientFingerprint = json.Text("fp"), CertificatePin = json.Text("pcs"),
            Reality = json.Text("pbk") is { } key ? (key, json.Text("sid")) : null,
        }.ApplyTo(node);
        // "type" is the header disguise here, and "path" doubles as service name and seed.
        new NodeTransport(NodeTransport.KindOf(json.Text("net"), json.Text("type")))
        {
            Path = json.Text("path"), Hosts = Some(json.Text("host")), ServiceName = json.Text("path"),
            Seed = json.Text("path"), Disguise = json.Text("type"),
        }.ApplyTo(node);
        return node;
    }

    [GeneratedRegex("^([0-9a-fA-F-]{36})-([0-9]+)$")]
    private static partial Regex UuidAndAlterId();

    /// <summary>The common VMess/VLESS form, https://github.com/XTLS/Xray-core/discussions/716.</summary>
    private static NodeBuilder VmessStandard(ShareLink link)
    {
        var node = Node(link, CoreProtocol.Vmess);
        var (first, second) = link.Login();
        // A much older draft put the transport in front: vmess://ws+tls:uuid-0@host:port.
        var old = UuidAndAlterId().Match(second ?? "");
        V2RayDetails.VmessUser(node, old.Success ? old.Groups[1].Value : first,
            old.Success ? ImportValues.AsInt(old.Groups[2].Value) : null, link.Query.Text("encryption"));
        if (old.Success && link.Query.Text("type") is null)
        {
            if (first.Contains("+tls", StringComparison.Ordinal))
                new TlsSettings { ServerName = link.Query.Text("tlsservername", "sni") }.ApplyTo(node);
            Transport(link.Query, NodeTransport.KindOf(first.Before('+'))).ApplyTo(node);
        }
        else
        {
            Tls(link.Query, required: false)?.ApplyTo(node);
            Transport(link.Query).ApplyTo(node);
        }
        node["packet-encoding"] = V2RayDetails.PacketEncoding(link.Query.Text("packetencoding"));
        return node;
    }

    private static NodeBuilder VmessShadowrocket(ShareLink link, string address)
    {
        var query = link.Query;
        var at = address.LastIndexOf('@');
        if (at < 0) throw NodeBuilder.Reject(SkipReason.Incomplete);
        var (host, port) = ShareLink.SplitAuthority(address[(at + 1)..]);
        var node = new NodeBuilder(link.Label.NullIfBlank() ?? query.Text("remarks", "remark") ?? link.Name, CoreProtocol.Vmess);
        node.Endpoint(host, ImportValues.AsInt(port));
        var login = address[..at];
        V2RayDetails.VmessUser(node, login.After(':', login), query.Int("alterid", "aid"), login.Before(':', ""));
        if (query.Flag("tls")) new TlsSettings
        {
            ServerName = query.Text("peer", "sni"), Insecure = query.Flag("allowinsecure"), Alpn = query.Strings("alpn"),
        }.ApplyTo(node);
        var parameter = query.Text("obfsparam");
        var headers = parameter?.TrimStart().StartsWith('{') == true ? Json(parameter)?.Headers() : null;
        new NodeTransport(query.Text("obfs") == "http" ? TransportKind.Http : NodeTransport.KindOf(query.Text("obfs")))
        {
            Path = query.Text("path"), ServiceName = query.Text("path"), Headers = headers ?? [],
            Hosts = headers is null ? Some(parameter) : [],
        }.ApplyTo(node);
        return node;
    }

    private static NodeBuilder Vless(ShareLink link)
    {
        var node = Node(link, CoreProtocol.Vless);
        node.Require("uuid", link.Login().User);
        node["encryption"] = TlsSettings.IsOff(link.Query.Text("encryption")) ? null : link.Query.Text("encryption");
        node["flow"] = V2RayDetails.Flow(link.Query.Text("flow"));
        Tls(link.Query, required: false)?.ApplyTo(node);
        Transport(link.Query).ApplyTo(node);
        node["packet-encoding"] = V2RayDetails.PacketEncoding(link.Query.Text("packetencoding"));
        return node;
    }

    private static NodeBuilder Trojan(ShareLink link)
    {
        var query = link.Query;
        var node = Node(link, CoreProtocol.Trojan, defaultPort: 443);
        node.Require("password", link.User);
        Tls(query, required: true)?.ApplyTo(node);
        // trojan-go writes its Shadowsocks layer as ss;method;password.
        if (query.Text("encryption")?.Split(';', 3) is [var layer, var method, var password] && layer.Equals("ss", StringComparison.OrdinalIgnoreCase))
            node["ss-opts"] = new Dictionary<string, object?> { ["enabled"] = true, ["method"] = method, ["password"] = password };
        if (query.Flag("ws")) new NodeTransport(TransportKind.WebSocket)
            { Path = query.Text("wspath", "path"), Hosts = Some(query.Text("host")) }.ApplyTo(node);
        else Transport(query).ApplyTo(node);
        return node;
    }

    private static NodeBuilder AnyTls(ShareLink link)
    {
        var node = Node(link, CoreProtocol.AnyTls, defaultPort: 443);
        var (first, second) = link.Login();
        node.Require("password", second ?? first);
        Tls(link.Query, required: true)?.ApplyTo(node);
        return node;
    }

    private static NodeBuilder Hysteria(ShareLink link)
    {
        var query = link.Query;
        var node = new NodeBuilder(link.Name, CoreProtocol.Hysteria);
        Ports(node, link, query.Text("mport"));
        node["auth-str"] = query.Text("auth") ?? (link.UserInfo is null ? null : link.Login() is var (user, password) ? password ?? user : null);
        node["protocol"] = query.Text("protocol");
        // The core has no default for the bandwidth and refuses the node without it.
        node["up"] = query.Text("upmbps", "up") ?? HysteriaDetails.DefaultUp;
        node["down"] = query.Text("downmbps", "down") ?? HysteriaDetails.DefaultDown;
        // The disguise is called obfs=xplus and its password obfsParam.
        node["obfs"] = query.Text("obfsparam", "obfs-password") ?? (query.Text("obfs") is { } obfs &&
            !obfs.Equals("xplus", StringComparison.OrdinalIgnoreCase) && !TlsSettings.IsOff(obfs) ? obfs : null);
        Tls(query, required: true)?.ApplyTo(node);
        return node;
    }

    private static NodeBuilder Hysteria2(ShareLink link)
    {
        var query = link.Query;
        var node = new NodeBuilder(link.Name, CoreProtocol.Hysteria2);
        Ports(node, link, query.Text("mport"));
        node["password"] = link.User.NullIfBlank() ?? query.Text("auth", "password");
        HysteriaDetails.Obfs(node, query.Text("obfs"), query.Text("obfs-password", "obfsparam"));
        node["up"] = query.Text("up", "upmbps");
        node["down"] = query.Text("down", "downmbps");
        node["hop-interval"] = ImportValues.AsInt(query.Text("hop-interval", "hopinterval", "hop_interval")?.TrimEnd('s'));
        Tls(query, required: true)?.ApplyTo(node);
        return node;
    }

    /// <summary><c>host:443</c>, <c>host:443,5000-6000</c>, <c>host:5000-6000</c> or nothing at all, which means 443.</summary>
    private static void Ports(NodeBuilder node, ShareLink link, string? separate)
    {
        var written = link.PortText;
        var range = written is not null && written.AsSpan().ContainsAny(',', '-') ? written : null;
        var hopping = range ?? separate;
        // The core ignores the base port when hopping is configured. An unreadable
        // range must not silently turn a hopping node into an ordinary endpoint.
        int? first = hopping is null ? null : FirstHoppingPort(hopping) ?? throw NodeBuilder.Reject(SkipReason.Incomplete);
        node.Endpoint(link.Host, written is null ? 443 : range is not null ? first : link.Port);
        node["ports"] = hopping;
    }

    internal static int? FirstHoppingPort(string text)
    {
        int? first = null;
        foreach (var part in text.Split(','))
        {
            var ends = part.Split('-');
            if (ends.Length > 2 || !Read(ends[0], out var from) || ends.Length == 2 && (!Read(ends[1], out var to) || to < from)) return null;
            first ??= from;
        }
        return first;

        static bool Read(string value, out int port) => int.TryParse(value, System.Globalization.NumberStyles.None,
            System.Globalization.CultureInfo.InvariantCulture, out port) && port is >= 1 and <= 65535;
    }

    private static NodeBuilder Tuic(ShareLink link)
    {
        var query = link.Query;
        var node = Node(link, CoreProtocol.Tuic, defaultPort: 443);
        var (first, second) = link.Login();
        var password = second ?? query.Text("password");
        if (string.IsNullOrWhiteSpace(password) && query.Text("version") == "4" || second is null && query.Text("token") is not null)
            node.Require("token", query.Text("token") ?? first);
        else
        {
            node.Require("uuid", first);
            node.Require("password", password);
        }
        node["congestion-controller"] = query.Text("congestion_control", "congestion-controller", "congestion");
        node["udp-relay-mode"] = query.Text("udp_relay_mode", "udp-relay-mode");
        if (query.Flag("disable_sni")) node["disable-sni"] = true;
        if (query.Flag("reduce_rtt", "zero_rtt_handshake")) node["reduce-rtt"] = true;
        Tls(query, required: true)?.ApplyTo(node);
        return node;
    }

    private static NodeBuilder WireGuard(ShareLink link)
    {
        var query = link.Query;
        return WireGuardDetails.Node(link.Name, link.User.NullIfBlank() ?? query.Text("privatekey", "private-key", "private_key"),
            query.Strings("address", "ip", "local_address"),
            [new(link.Host, link.Port, query.Text("publickey", "public-key", "public_key", "peer_public_key"),
                query.Text("presharedkey", "preshared-key", "pre-shared-key", "pre_shared_key", "psk"),
                WireGuardDetails.Reserved(query.Get("reserved")), KeepAlive: query.Int("keepalive", "persistentkeepalive"))],
            query.Int("mtu"), query.Strings("dns"));
    }

    private static NodeBuilder Socks(ShareLink link) => WithLogin(Node(link, CoreProtocol.Socks5), link);

    private static NodeBuilder Http(ShareLink link)
    {
        var secure = link.Scheme == "https";
        var node = WithLogin(Node(link, CoreProtocol.Http, secure ? 443 : null), link);
        Tls(link.Query, required: secure)?.ApplyTo(node);
        return node;
    }

    private static NodeBuilder WithLogin(NodeBuilder node, ShareLink link)
    {
        (node["username"], node["password"]) = link.Login();
        return node;
    }

    private static NodeBuilder Snell(ShareLink link)
    {
        var query = link.Query;
        var node = Node(link, CoreProtocol.Snell);
        node.Require("psk", link.User.NullIfBlank() ?? query.Text("psk"));
        var version = query.Int("version");
        node["version"] = version;
        // Versions 1 and 2 cannot carry UDP and the core refuses the combination.
        if (version >= 3) node["udp"] = true;
        if (!TlsSettings.IsOff(query.Text("obfs"))) node["obfs-opts"] = new Dictionary<string, object?>
            { ["mode"] = query.Text("obfs"), ["host"] = query.Text("obfs-host", "host") };
        return node;
    }

    private static NodeBuilder Ssh(ShareLink link)
    {
        var node = Node(link, CoreProtocol.Ssh, defaultPort: 22);
        var (user, password) = link.Login();
        node.Require("username", user);
        node["password"] = password;
        if (link.Query.Text("privatekey", "private-key", "pk") is { } key)
            node["private-key"] = ImportValues.DecodeBase64(key) is { } pem && pem.Contains("PRIVATE KEY", StringComparison.Ordinal) ? pem : key;
        node["host-key"] = link.Query.Strings("hostkey", "host-key");
        return node;
    }

    /// <summary>One link lists several port and transport pairs, and each is a node for the core.</summary>
    private static IEnumerable<NodeBuilder> Mieru(ShareLink link)
    {
        var pairs = link.RawQuery.Split('&').Select(pair => (Key: pair.Before('='), Value: ImportValues.PercentDecode(pair.After('=')))).ToList();
        var ports = pairs.Where(pair => pair.Key == "port").Select(pair => pair.Value).ToList();
        var transports = pairs.Where(pair => pair.Key == "protocol").Select(pair => pair.Value).ToList();
        if (ports.Count == 0 || ports.Count != transports.Count) throw NodeBuilder.Reject(SkipReason.Incomplete);
        var name = link.Label.NullIfBlank() ?? link.Query.Text("profile") ?? link.Name;
        var (user, password) = link.Login();
        foreach (var (port, transport) in ports.Zip(transports))
        {
            var node = new NodeBuilder(ports.Count == 1 ? name : $"{name} {port}/{transport}", CoreProtocol.Mieru);
            node.Endpoint(link.Host, FirstHoppingPort(port));
            if (port.Contains('-')) { node.Remove("port"); node["port-range"] = port; }
            node["transport"] = transport.ToUpperInvariant();
            node.Require("username", user);
            node.Require("password", password);
            node["multiplexing"] = link.Query.Text("multiplexing");
            node["handshake-mode"] = link.Query.Text("handshake-mode");
            node["traffic-pattern"] = link.Query.Text("traffic-pattern");
            yield return node;
        }
    }

    /// <summary>Null when the link asks for no TLS and the protocol does not imply it.</summary>
    private static TlsSettings? Tls(Fields query, bool required)
    {
        var security = query.Text("security")?.ToLowerInvariant();
        if (!required && security != "reality" && security?.EndsWith("tls", StringComparison.Ordinal) != true && !query.Flag("tls")) return null;
        var key = query.Text("pbk", "publickey");
        if (security == "reality" && key is null) throw NodeBuilder.Reject(SkipReason.Incomplete);
        return new()
        {
            ServerName = query.Text("sni", "peer", "servername"), Alpn = query.Strings("alpn"),
            Insecure = query.Flag("allowinsecure", "allow_insecure", "insecure", "skip-cert-verify"),
            ClientFingerprint = query.Text("fp", "fingerprint"), CertificatePin = query.Text("pcs", "pinsha256", "hpkp"),
            Reality = key is null ? null : (key, query.Text("sid", "shortid")), Ech = query.Text("ech"),
        };
    }

    private static NodeTransport Transport(Fields query, TransportKind? given = null)
    {
        var kind = given ?? NodeTransport.KindOf(query.Text("type", "network", "net"), query.Text("headertype"));
        var extra = kind == TransportKind.Xhttp ? Json(query.Text("extra")) ?? ImportValues.NoFields : null;
        var xhttp = extra is null ? [] : XhttpOptions.Read(extra);
        if (extra is not null && query.Text("mode") is { } mode) xhttp["mode"] = mode;
        return new(kind)
        {
            Path = query.Text("path"), Hosts = Some(query.Text("host")), ServiceName = query.Text("servicename", "service-name"),
            Method = query.Text("method"), EarlyData = query.Int("ed"), EarlyDataHeader = query.Text("eh") ?? "Sec-WebSocket-Protocol",
            Seed = query.Text("seed"), Disguise = query.Text("headertype"), Xhttp = xhttp,
        };
    }

    private static List<string> Some(string? value) => value is null ? [] : [value];

    private static Fields? Json(string? text) => text is null ? null : ImportValues.ParseJson(text) as Fields;
}
