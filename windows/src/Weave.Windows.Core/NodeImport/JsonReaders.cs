namespace Weave.Windows.Core;

/// <summary><c>outbounds</c> and <c>endpoints</c> of a sing-box configuration, including the fields of older releases.</summary>
internal static class SingBoxReader
{
    // Routing helpers without a server of their own.
    private static readonly HashSet<string> Local = ["direct", "block", "dns", "selector", "urltest", "fallback", "group"];

    private static IEnumerable<Fields> Rows(Fields root) => root.Objects("outbounds").Concat(root.Objects("endpoints"));

    internal static bool Matches(Fields root) => Rows(root).Any(row => row.Text("type") is not null);

    internal static NodeCollector Read(Fields root)
    {
        var rows = Rows(root).ToList();
        var byTag = new Dictionary<string, Fields>(StringComparer.Ordinal);
        foreach (var row in rows) if (row.Text("tag") is { } tag) byTag[tag] = row;
        var collector = new NodeCollector();
        for (var index = 0; index < rows.Count; index++)
        {
            var row = rows[index];
            var type = row.Text("type")?.ToLowerInvariant() ?? "";
            // A ShadowTLS outbound is the outer layer of the node that dials through it.
            if (Local.Contains(type) || type == "shadowtls") continue;
            var name = row.Text("tag") ?? L.F($"{type} 节点 {index + 1}");
            collector.Collect(name, () => Convert(row, type, name, byTag));
        }
        return collector;
    }

    private static NodeBuilder Convert(Fields row, string type, string name, Dictionary<string, Fields> byTag)
    {
        var via = row.Text("detour") is { } next ? byTag.GetValueOrDefault(next) : null;
        var outer = via?.Text("type") == "shadowtls" ? via : null;
        // Going through a group or a local outbound is routing, which stays with the user. Another
        // server in between is part of the node, and it cannot be reached without that server.
        if (via is not null && outer is null && !Local.Contains(via.Text("type")?.ToLowerInvariant() ?? "")) throw NodeBuilder.Reject(SkipReason.Option);
        if (type == "wireguard") return WireGuard(row, name);
        var protocol = type switch
        {
            "shadowsocks" => CoreProtocol.Shadowsocks, "shadowsocksr" => CoreProtocol.ShadowsocksR, "vmess" => CoreProtocol.Vmess,
            "vless" => CoreProtocol.Vless, "trojan" => CoreProtocol.Trojan, "anytls" => CoreProtocol.AnyTls,
            "hysteria" => CoreProtocol.Hysteria, "hysteria2" => CoreProtocol.Hysteria2, "tuic" => CoreProtocol.Tuic,
            "socks" => CoreProtocol.Socks5, "http" => CoreProtocol.Http, "ssh" => CoreProtocol.Ssh,
            _ => throw NodeBuilder.Reject(SkipReason.Protocol),
        };
        if (outer is not null && type != "shadowsocks") throw NodeBuilder.Reject(SkipReason.Option);
        var node = new NodeBuilder(name, protocol);
        var hopping = string.Join(',', row.Strings("server_ports").Select(range => range.Replace(':', '-')));
        node.Endpoint((outer ?? row).Text("server"), (outer ?? row).Int("server_port") ?? ShareLinkReader.FirstHoppingPort(hopping));
        switch (type)
        {
            case "shadowsocks":
                ShadowsocksDetails.Credentials(node, row.Text("method"), row.Text("password"));
                if (row.Text("plugin") is { } plugin) ShadowsocksDetails.Plugin(node, plugin, row.Text("plugin_opts") ?? "");
                if (outer is not null)
                {
                    var layer = Tls(outer);
                    ShadowsocksDetails.ShadowTls(node, layer?.ServerName ?? outer.Text("server"), outer.Text("password"), outer.Int("version"), layer);
                }
                if (row.Flag("udp_over_tcp") || row.Object("udp_over_tcp")?.Flag("enabled") == true)
                {
                    node["udp-over-tcp"] = true;
                    node["udp-over-tcp-version"] = row.Object("udp_over_tcp")?.Int("version") ?? 2;
                }
                break;
            case "shadowsocksr":
                node.Require("password", row.Text("password"));
                node.Require("cipher", ShadowsocksDetails.Cipher(row.Text("method") ?? ""));
                node["obfs"] = row.Text("obfs") ?? "plain";
                node["protocol"] = row.Text("protocol") ?? "origin";
                node["obfs-param"] = row.Text("obfs_param");
                node["protocol-param"] = row.Text("protocol_param");
                break;
            case "vmess":
                V2RayDetails.VmessUser(node, row.Text("uuid"), row.Int("alter_id"), row.Text("security"));
                if (row.Flag("global_padding")) node["global-padding"] = true;
                if (row.Flag("authenticated_length")) node["authenticated-length"] = true;
                node["packet-encoding"] = V2RayDetails.PacketEncoding(row.Text("packet_encoding"));
                break;
            case "vless":
                node.Require("uuid", row.Text("uuid"));
                node["flow"] = V2RayDetails.Flow(row.Text("flow"));
                node["packet-encoding"] = V2RayDetails.PacketEncoding(row.Text("packet_encoding"));
                break;
            case "trojan" or "anytls": node.Require("password", row.Text("password")); break;
            case "hysteria":
                node["auth-str"] = row.Text("auth_str");
                node["auth"] = row.Text("auth");
                node["obfs"] = row.Text("obfs");
                node["up"] = row.Text("up", "up_mbps") ?? HysteriaDetails.DefaultUp;
                node["down"] = row.Text("down", "down_mbps") ?? HysteriaDetails.DefaultDown;
                node["recv-window-conn"] = row.Int("recv_window_conn");
                node["recv-window"] = row.Int("recv_window");
                if (row.Flag("disable_mtu_discovery")) node["disable-mtu-discovery"] = true;
                break;
            case "hysteria2":
                node.Require("password", row.Text("password"));
                if (row.Object("obfs") is { } obfs) HysteriaDetails.Obfs(node, obfs.Text("type"), obfs.Text("password"));
                node["up"] = row.Text("up_mbps");
                node["down"] = row.Text("down_mbps");
                break;
            case "tuic":
                node.Require("uuid", row.Text("uuid"));
                node.Require("password", row.Text("password"));
                node["congestion-controller"] = row.Text("congestion_control");
                node["udp-relay-mode"] = row.Text("udp_relay_mode");
                if (row.Flag("udp_over_stream")) node["udp-over-stream"] = true;
                if (row.Flag("zero_rtt_handshake")) node["reduce-rtt"] = true;
                if (row.Object("tls")?.Flag("disable_sni") == true) node["disable-sni"] = true;
                break;
            case "socks" or "http":
                if (type == "socks" && row.Text("version")?.StartsWith('4') == true) throw NodeBuilder.Reject(SkipReason.Protocol);
                node["username"] = row.Text("username");
                node["password"] = row.Text("password");
                if (type == "http" && row.Object("headers") is { } headers)
                    node["headers"] = headers.Headers().ToDictionary(pair => pair.Key, object? (pair) => pair.Value);
                break;
            case "ssh":
                node["username"] = row.Text("user") ?? "root";
                node["password"] = row.Text("password");
                node["private-key"] = Pem(row, "private_key");
                node["private-key-passphrase"] = row.Text("private_key_passphrase");
                node["host-key"] = row.Strings("host_key");
                node["host-key-algorithms"] = row.Strings("host_key_algorithms");
                break;
        }
        if (hopping.Length > 0)
        {
            node["ports"] = hopping;
            node["hop-interval"] = ImportValues.AsInt(row.Text("hop_interval")?.TrimEnd('s'));
        }
        Tls(row)?.ApplyTo(node);
        if (row.Object("transport") is { } transport) Transport(transport, row).ApplyTo(node);
        if (row.Object("multiplex") is { } multiplex && multiplex.Flag("enabled")) node["smux"] = Multiplex(multiplex);
        return node;
    }

    private static TlsSettings? Tls(Fields row)
    {
        if (row.Object("tls") is not { } tls || !tls.Flag("enabled")) return null;
        // The core can only verify against the public authorities, so these nodes could never connect.
        if (!tls.Flag("insecure") && (tls.Get("certificate") is not null || tls.Get("certificate_public_key_sha256") is not null))
            throw NodeBuilder.Reject(SkipReason.Option);
        var reality = tls.Object("reality") is { } r && r.Text("enabled") != "false" ? r : null;
        var utls = tls.Object("utls") is { } u && u.Text("enabled") != "false" ? u : null;
        var ech = tls.Object("ech") is { } e && e.Flag("enabled") ? e : null;
        var echConfig = ech is null ? null : string.Concat((Pem(ech, "config") ?? "").Split('\n').Where(line => !line.Contains("-----")).Select(line => line.Trim()));
        return new()
        {
            ServerName = tls.Text("server_name"), Alpn = tls.Strings("alpn"), Insecure = tls.Flag("insecure"),
            ClientFingerprint = utls is null ? null : utls.Text("fingerprint") ?? TlsSettings.DefaultBrowser,
            Reality = reality is null ? null : (reality.Text("public_key") ?? throw NodeBuilder.Reject(SkipReason.Incomplete), reality.Text("short_id")),
            Ech = ech is null ? null : echConfig.NullIfBlank() ?? "+",
            ClientCertificate = Pem(tls, "client_certificate"), ClientKey = Pem(tls, "client_key"),
        };
    }

    // A PEM block is written either as one string or as a list of its lines.
    private static string? Pem(Fields row, string key) =>
        row.Get(key) is List<object?> lines ? string.Join('\n', lines).NullIfBlank() : row.Text(key);

    private static NodeTransport Transport(Fields settings, Fields row)
    {
        var name = settings.Text("type");
        // sing-box speaks HTTP/2 over TLS and HTTP/1.1 without it under the same name.
        var kind = name == "http" && row.Object("tls")?.Flag("enabled") != true ? TransportKind.Http : NodeTransport.KindOf(name);
        return new(kind)
        {
            Path = settings.Text("path"), Hosts = settings.Strings("host"), Headers = settings.Object("headers")?.Headers() ?? [],
            ServiceName = settings.Text("service_name"), Method = settings.Text("method"),
            EarlyData = settings.Int("max_early_data"), EarlyDataHeader = settings.Text("early_data_header_name"),
        };
    }

    private static Dictionary<string, object?> Multiplex(Fields settings) => new()
    {
        ["enabled"] = true, ["protocol"] = settings.Text("protocol") ?? "h2mux", ["max-connections"] = settings.Int("max_connections"),
        ["min-streams"] = settings.Int("min_streams"), ["max-streams"] = settings.Int("max_streams"),
        ["padding"] = settings.Flag("padding") ? true : null,
        ["brutal-opts"] = settings.Object("brutal") is { } brutal && brutal.Flag("enabled")
            ? new Dictionary<string, object?> { ["enabled"] = true, ["up"] = brutal.Text("up_mbps"), ["down"] = brutal.Text("down_mbps") } : null,
    };

    private static NodeBuilder WireGuard(Fields row, string name)
    {
        // Since 1.11 WireGuard is an endpoint with peers[].address; before that an outbound.
        var peers = row.Objects("peers");
        var legacy = peers.Count == 0;
        if (legacy) peers = [row];
        return WireGuardDetails.Node(name, row.Text("private_key"), row.Strings("address", "local_address"),
            peers.Select(peer => new WireGuardPeer((legacy ? null : peer.Text("address")) ?? peer.Text("server"), peer.Int("port", "server_port"),
                peer.Text("public_key", "peer_public_key") ?? row.Text("peer_public_key"), peer.Text("pre_shared_key") ?? row.Text("pre_shared_key"),
                WireGuardDetails.Reserved(peer.Get("reserved") ?? row.Get("reserved")), peer.Strings("allowed_ips"),
                peer.Int("persistent_keepalive_interval"))).ToList(), row.Int("mtu"));
    }
}

/// <summary><c>outbounds</c> of V2Ray and Xray configurations, also as a list of complete configurations.</summary>
internal static class XrayReader
{
    private static readonly HashSet<string> Local = ["freedom", "blackhole", "dns", "loopback"];

    internal static bool Matches(Fields root) => root.Objects("outbounds").Any(row => row.Text("protocol") is not null) ||
        root.Object("outbound")?.Text("protocol") is not null;

    internal static NodeCollector Read(IEnumerable<Fields> roots)
    {
        var collector = new NodeCollector();
        foreach (var root in roots)
        {
            var outbounds = root.Objects("outbounds");
            if (outbounds.Count == 0 && root.Object("outbound") is { } single) outbounds = [single];
            // Every configuration of such a list has the same tags; its remark is the node's name.
            var remark = root.Text("remarks", "remark", "ps");
            for (var index = 0; index < outbounds.Count; index++)
            {
                var outbound = outbounds[index];
                var protocol = outbound.Text("protocol")?.ToLowerInvariant() ?? "";
                if (Local.Contains(protocol)) continue;
                var tag = outbound.Text("tag");
                var name = remark is null ? tag ?? L.F($"{protocol} 节点 {index + 1}")
                    : index == 0 || tag is null or "proxy" ? remark : $"{remark} {tag}";
                collector.Collect(name, () =>
                {
                    // Outbounds that only fragment or bind locally are not needed to reach the server.
                    var via = outbound.Object("streamSettings")?.Object("sockopt")?.Text("dialerProxy") ?? outbound.Object("proxySettings")?.Text("tag");
                    if (via is not null && outbounds.Any(item => item.Text("tag") == via && !Local.Contains(item.Text("protocol")?.ToLowerInvariant() ?? "")))
                        throw NodeBuilder.Reject(SkipReason.Option);
                    return Convert(outbound, protocol, name);
                });
            }
        }
        return collector;
    }

    private static List<NodeBuilder> Convert(Fields outbound, string protocol, string name)
    {
        var settings = outbound.Object("settings") ?? throw NodeBuilder.Reject(SkipReason.Incomplete);
        if (protocol == "wireguard") return [WireGuard(settings, name)];
        var type = protocol switch
        {
            "shadowsocks" or "shadowsocks-2022" => CoreProtocol.Shadowsocks, "socks" => CoreProtocol.Socks5, "http" => CoreProtocol.Http,
            "vmess" => CoreProtocol.Vmess, "vless" => CoreProtocol.Vless, "trojan" => CoreProtocol.Trojan, "hysteria" => CoreProtocol.Hysteria2,
            _ => throw NodeBuilder.Reject(SkipReason.Protocol),
        };
        // Newer Xray also accepts the single server's fields directly inside settings.
        var servers = settings.Objects("vnext");
        if (servers.Count == 0) servers = settings.Objects("servers");
        if (servers.Count == 0 && settings.Text("address") is not null) servers = [settings];
        if (servers.Count == 0) throw NodeBuilder.Reject(SkipReason.Incomplete);
        // Xray balances over several servers or users. As separate nodes none of them is lost.
        var pairs = servers.SelectMany(server => server.Objects("users") is { Count: > 0 } users
            ? users.Select(user => (server, user)) : [(server, server)]).ToList();
        return pairs.Select((pair, index) => Node(pairs.Count == 1 ? name : $"{name} {index + 1}", type, pair.server, pair.Item2, outbound)).ToList();
    }

    private static NodeBuilder Node(string name, CoreProtocol type, Fields server, Fields user, Fields outbound)
    {
        var node = new NodeBuilder(name, type);
        node.Endpoint(server.Text("address"), server.Int("port"));
        var stream = outbound.Object("streamSettings") ?? ImportValues.NoFields;
        switch (type.Type)
        {
            case "vmess":
                V2RayDetails.VmessUser(node, user.Text("id"), user.Int("alterId"), user.Text("security"));
                if (user.Text("experiments")?.Contains("AuthenticatedLength", StringComparison.Ordinal) == true) node["authenticated-length"] = true;
                break;
            case "vless":
                node.Require("uuid", user.Text("id"));
                node["encryption"] = TlsSettings.IsOff(user.Text("encryption")) ? null : user.Text("encryption");
                node["flow"] = V2RayDetails.Flow(user.Text("flow"));
                break;
            case "trojan": node.Require("password", server.Text("password") ?? user.Text("password")); break;
            case "ss":
                ShadowsocksDetails.Credentials(node, server.Text("method"), server.Text("password"));
                if (server.Flag("uot"))
                {
                    node["udp-over-tcp"] = true;
                    node["udp-over-tcp-version"] = server.Int("UoTVersion", "uotVersion") ?? 2;
                }
                break;
            case "hysteria2":
                var options = stream.Object("hysteriaSettings") ?? ImportValues.NoFields;
                if ((options.Int("version") ?? 2) != 2) throw NodeBuilder.Reject(SkipReason.Option);
                node["password"] = options.Text("auth");
                node["up"] = options.Text("up");
                node["down"] = options.Text("down");
                break;
            default:
                node["username"] = user.Text("user");
                node["password"] = user.Text("pass");
                break;
        }
        Tls(stream)?.ApplyTo(node);
        if (type.Type != "hysteria2") Transport(stream).ApplyTo(node);
        return node;
    }

    /// <summary>Also used for the download half of XHTTP, which carries its own stream settings.</summary>
    internal static TlsSettings? Tls(Fields stream)
    {
        var security = stream.Text("security")?.ToLowerInvariant();
        if (TlsSettings.IsOff(security)) return null;
        if (security is not ("tls" or "xtls" or "reality")) throw NodeBuilder.Reject(SkipReason.Option);
        var isReality = security == "reality";
        var settings = stream.Object(isReality ? "realitySettings" : "tlsSettings") ?? stream.Object("xtlsSettings") ?? ImportValues.NoFields;
        var insecure = settings.Flag("allowInsecure");
        if (!insecure && settings.Objects("certificates").Any(item => item.Text("usage")?.StartsWith("verify", StringComparison.Ordinal) == true))
            throw NodeBuilder.Reject(SkipReason.Option);
        return new()
        {
            ServerName = settings.Text("serverName"), Alpn = settings.Strings("alpn"), Insecure = insecure,
            ClientFingerprint = settings.Text("fingerprint"), CertificatePin = settings.Strings("pinnedPeerCertSha256").FirstOrDefault(),
            // Recent releases call the public key "password" on the client side.
            Reality = !isReality ? null : (settings.Text("publicKey", "password") ?? throw NodeBuilder.Reject(SkipReason.Incomplete), settings.Text("shortId")),
            Ech = settings.Text("echConfigList"),
        };
    }

    private static NodeTransport Transport(Fields stream)
    {
        var header = (stream.Object("tcpSettings") ?? stream.Object("rawSettings"))?.Object("header");
        var kind = NodeTransport.KindOf(stream.Text("network", "method"), header?.Text("type"));
        var settings = kind switch
        {
            TransportKind.Http => header?.Object("request"),
            TransportKind.H2 => stream.Object("httpSettings"),
            TransportKind.WebSocket => stream.Object("wsSettings"),
            TransportKind.HttpUpgrade => stream.Object("httpupgradeSettings"),
            TransportKind.Grpc => stream.Object("grpcSettings"),
            TransportKind.Xhttp => stream.Object("xhttpSettings") ?? stream.Object("splithttpSettings"),
            TransportKind.Kcp => stream.Object("kcpSettings"),
            _ => null,
        } ?? ImportValues.NoFields;
        var xhttp = new Dictionary<string, object?>();
        if (kind == TransportKind.Xhttp)
        {
            var merged = settings.ToDictionary(pair => pair.Key, pair => pair.Value);
            foreach (var (key, value) in settings.Object("extra") ?? ImportValues.NoFields) merged[key] = value;
            xhttp = XhttpOptions.Read(merged);
        }
        return new(kind)
        {
            Path = settings.Text("path") ?? string.Join(',', settings.Strings("path")).NullIfBlank(), Hosts = settings.Strings("host"),
            Headers = settings.Object("headers")?.Headers() ?? [], ServiceName = settings.Text("serviceName"), Method = settings.Text("method"),
            EarlyData = settings.Int("maxEarlyData"), EarlyDataHeader = settings.Text("earlyDataHeaderName"),
            Seed = settings.Text("seed"), Disguise = settings.Object("header")?.Text("type"), Xhttp = xhttp,
        };
    }

    private static NodeBuilder WireGuard(Fields settings, string name) =>
        WireGuardDetails.Node(name, settings.Text("secretKey"), settings.Strings("address"), settings.Objects("peers").Select(peer =>
        {
            var (host, port) = ShareLink.SplitAuthority(peer.Text("endpoint") ?? "");
            return new WireGuardPeer(host, ImportValues.AsInt(port), peer.Text("publicKey"), peer.Text("preSharedKey"),
                WireGuardDetails.Reserved(settings.Get("reserved")), peer.Strings("allowedIPs"), peer.Int("keepAlive"));
        }).ToList(), settings.Int("mtu"));
}

/// <summary>SIP008 online configuration: <c>servers</c>, or the bare list written by older generators.</summary>
internal static class Sip008Reader
{
    internal static List<Fields>? Servers(object? root)
    {
        var list = root switch { Fields fields => fields.Objects("servers"), List<object?> rows => rows.OfType<Fields>().ToList(), _ => [] };
        return list.Any(row => row.Text("server") is not null && row.Text("method") is not null) ? list : null;
    }

    internal static NodeCollector Read(List<Fields> servers)
    {
        var collector = new NodeCollector();
        foreach (var (row, index) in servers.Select((row, index) => (row, index)))
        {
            var name = row.Text("remarks", "remark", "name") ?? L.F($"{"ss"} 节点 {index + 1}");
            collector.Collect(name, () =>
            {
                var node = new NodeBuilder(name, CoreProtocol.Shadowsocks);
                node.Endpoint(row.Text("server"), row.Int("server_port", "port"));
                ShadowsocksDetails.Credentials(node, row.Text("method"), row.Text("password"));
                if (row.Text("plugin") is { } plugin) ShadowsocksDetails.Plugin(node, plugin, row.Text("plugin_opts") ?? "");
                return node;
            });
        }
        return collector;
    }
}

/// <summary>The <c>wg-quick</c> file every WireGuard provider offers, with the AmneziaWG additions.</summary>
internal static class WireGuardConfReader
{
    internal static bool Matches(string text)
    {
        var lines = text.Split('\n').Select(line => line.Trim()).ToList();
        return lines.Any(line => line.Equals("[Interface]", StringComparison.OrdinalIgnoreCase)) &&
            lines.Any(line => line.Equals("[Peer]", StringComparison.OrdinalIgnoreCase));
    }

    internal static NodeCollector Read(string text)
    {
        string? label = null;
        var local = new Dictionary<string, object?>();
        var peers = new List<Dictionary<string, object?>>();
        Dictionary<string, object?>? section = null;
        foreach (var raw in text.Split('\n'))
        {
            var line = raw.Trim();
            if (line.StartsWith('#') || line.StartsWith(';'))
            {
                var comment = line[1..].Trim();
                if (label is null && comment.Length > 0) label = (comment.StartsWith("Name", StringComparison.OrdinalIgnoreCase) ? comment.After('=', comment) : comment).Trim();
                continue;
            }
            if (line.StartsWith('['))
            {
                if (line.Equals("[Interface]", StringComparison.OrdinalIgnoreCase)) section = local;
                else if (line.Equals("[Peer]", StringComparison.OrdinalIgnoreCase)) peers.Add(section = []);
                else section = null;
                continue;
            }
            if (section is null || line.IndexOf('=') < 1) continue;
            var key = line.Before('=').Trim().ToLowerInvariant();
            var value = line.After('=');
            var note = value.IndexOf(" #", StringComparison.Ordinal);
            value = (note < 0 ? value : value[..note]).Trim();
            // Address, DNS and AllowedIPs may be repeated instead of listed.
            section[key] = section.TryGetValue(key, out var old) ? $"{old},{value}" : value;
        }
        var name = label is { Length: > 0 and <= 60 } ? label : "WireGuard";
        var collector = new NodeCollector();
        collector.Collect(name, () => WireGuardDetails.Node(name, ((Fields)local).Text("privatekey"), ((Fields)local).Strings("address"),
            peers.Select(row =>
            {
                Fields peer = row;
                var (host, port) = ShareLink.SplitAuthority(peer.Text("endpoint") ?? "");
                return new WireGuardPeer(host, ImportValues.AsInt(port), peer.Text("publickey"), peer.Text("presharedkey"),
                    WireGuardDetails.Reserved(peer.Get("reserved") ?? ((Fields)local).Get("reserved")), peer.Strings("allowedips"), peer.Int("persistentkeepalive"));
            }).ToList(), ((Fields)local).Int("mtu"), ((Fields)local).Strings("dns"), WireGuardDetails.Amnezia(local)));
        return collector;
    }
}
