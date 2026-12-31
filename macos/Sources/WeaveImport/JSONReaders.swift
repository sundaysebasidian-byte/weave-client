import Foundation

/// `outbounds` and `endpoints` of a sing-box configuration, including the fields of older releases.
enum SingBoxReader {
    /// Routing helpers without a server of their own.
    private static let local: Set<String> = ["direct", "block", "dns", "selector", "urltest", "fallback", "group"]

    private static func outbounds(_ root: Fields) -> [Fields] { root.objects("outbounds") + root.objects("endpoints") }

    static func matches(_ root: Fields) -> Bool { outbounds(root).contains { $0.text("type") != nil } }

    static func read(_ root: Fields) throws -> ConvertedNodes {
        let outbounds = outbounds(root)
        var byTag: [String: Fields] = [:]
        for row in outbounds { if let tag = row.text("tag") { byTag[tag] = row } }
        var collector = NodeCollector()
        for (index, outbound) in outbounds.enumerated() {
            let type = outbound.text("type")?.lowercased() ?? ""
            // A ShadowTLS outbound is the outer layer of the node that dials through it.
            if local.contains(type) || type == "shadowtls" { continue }
            let name = outbound.text("tag") ?? "\(type) 节点 \(index + 1)"
            try collector.collect(name) {
                let node = try convert(outbound, type, name, byTag)
                // Going through a group or a local outbound is routing, which stays with the user.
                let detour = outbound.text("detour").flatMap { next -> String? in
                    guard let kind = byTag[next]?.text("type")?.lowercased(), !local.contains(kind), kind != "shadowtls" else { return nil }
                    return next
                }
                node.set("dialer-proxy", detour)
                return [node]
            }
        }
        return try collector.finish("sing-box 中没有可转换的代理出站")
    }

    private static func convert(_ row: Fields, _ type: String, _ name: String, _ byTag: [String: Fields]) throws -> ProxyNode {
        if type == "wireguard" { return try wireGuard(row, name) }
        if type == "tailscale" { return try tailscale(row, name) }
        let proto: CoreProtocol
        switch type {
        case "shadowsocks": proto = .shadowsocks
        case "shadowsocksr": proto = .shadowsocksR
        case "vmess": proto = .vmess
        case "vless": proto = .vless
        case "trojan": proto = .trojan
        case "anytls": proto = .anytls
        case "hysteria": proto = .hysteria
        case "hysteria2": proto = .hysteria2
        case "tuic": proto = .tuic
        case "socks": proto = .socks5
        case "http": proto = .http
        case "ssh": proto = .ssh
        default: throw NodeRejected(.unknownProtocol, "sing-box %@ 出站暂不支持安全转换", type)
        }
        let node = ProxyNode(name, proto)
        func required(_ key: String) throws {
            try node.require(key, row.text(key), "JSON 出站缺少必要的认证字段，未导入任何节点")
        }
        let outer = row.text("detour").flatMap { byTag[$0] }.flatMap { $0.text("type") == "shadowtls" ? $0 : nil }
        if outer != nil && proto != .shadowsocks { throw node.reject(.option, unsupportedTransport) }
        let hopping = row.strings("server_ports").map { $0.replacingOccurrences(of: ":", with: "-") }
        let endpoint = outer ?? row
        try node.endpoint(endpoint.text("server"), endpoint.int("server_port") ?? hopping.first.flatMap { Int($0.prefix { $0 != "-" }) })
        switch proto {
        case .shadowsocks:
            try required("password")
            try Shadowsocks.credentials(node, row.text("method"), row.text("password"))
            if let plugin = row.text("plugin") { try Shadowsocks.plugin(node, plugin, row.text("plugin_opts") ?? "") }
            if let outer {
                let outerTLS = try tls(outer, node)
                try Shadowsocks.shadowTLS(node, outerTLS?.serverName ?? outer.text("server"), outer.text("password"), outer.int("version"), outerTLS)
            }
            if row.flag("udp_over_tcp") || row.obj("udp_over_tcp")?.flag("enabled") == true {
                node.set("udp-over-tcp", .bool(true))
                node.set("udp-over-tcp-version", row.obj("udp_over_tcp")?.int("version") ?? 2)
            }
        case .shadowsocksR:
            try required("password")
            node.set("cipher", Shadowsocks.cipher(row.text("method") ?? ""))
            node.set("obfs", row.text("obfs") ?? "plain")
            node.set("protocol", row.text("protocol") ?? "origin")
            node.set("obfs-param", row.text("obfs_param"))
            node.set("protocol-param", row.text("protocol_param"))
        case .vmess:
            try required("uuid")
            node.set("alterId", row.int("alter_id") ?? 0)
            node.set("cipher", vmessCipher(row.text("security")))
            if row.flag("global_padding") { node.set("global-padding", .bool(true)) }
            if row.flag("authenticated_length") { node.set("authenticated-length", .bool(true)) }
            packetEncoding(node, row.text("packet_encoding"))
        case .vless:
            try required("uuid")
            node.set("flow", flow(row.text("flow")))
            packetEncoding(node, row.text("packet_encoding"))
        case .trojan, .anytls:
            try required("password")
        case .hysteria:
            node.set("auth-str", row.text("auth_str"))
            node.set("auth", row.text("auth"))
            node.set("obfs", row.text("obfs"))
            node.set("up", row.text("up", "up_mbps") ?? Hysteria.defaultUp)
            node.set("down", row.text("down", "down_mbps") ?? Hysteria.defaultDown)
            node.set("recv-window-conn", row.int("recv_window_conn"))
            node.set("recv-window", row.int("recv_window"))
            if row.flag("disable_mtu_discovery") { node.set("disable-mtu-discovery", .bool(true)) }
        case .hysteria2:
            try required("password")
            if let obfs = row.obj("obfs") { try Hysteria.obfs(node, obfs.text("type"), obfs.text("password")) }
            node.set("up", row.text("up_mbps"))
            node.set("down", row.text("down_mbps"))
        case .tuic:
            try required("uuid")
            try required("password")
            node.set("congestion-controller", row.text("congestion_control"))
            node.set("udp-relay-mode", row.text("udp_relay_mode"))
            if row.flag("udp_over_stream") { node.set("udp-over-stream", .bool(true)) }
            if row.flag("zero_rtt_handshake") { node.set("reduce-rtt", .bool(true)) }
            if row.obj("tls")?.flag("disable_sni") == true { node.set("disable-sni", .bool(true)) }
        case .socks5, .http:
            if proto == .socks5 && row.text("version")?.hasPrefix("4") == true {
                throw node.reject(.unknownProtocol, "sing-box %@ 出站暂不支持安全转换", type)
            }
            node.set("username", row.text("username"))
            node.set("password", row.text("password"))
            if proto == .http { node.set("headers", NodeValue(row.obj("headers")?.headers())) }
        case .ssh:
            node.set("username", row.text("user") ?? "root")
            node.set("password", row.text("password"))
            node.set("private-key", pem(row, "private_key"))
            node.set("private-key-passphrase", row.text("private_key_passphrase"))
            node.set("host-key", NodeValue(row.strings("host_key")))
            node.set("host-key-algorithms", NodeValue(row.strings("host_key_algorithms")))
        default:
            break
        }
        if !hopping.isEmpty {
            node.set("ports", hopping.joined(separator: ","))
            node.set("hop-interval", row.text("hop_interval").flatMap { Int($0.hasSuffix("s") ? String($0.dropLast()) : $0) })
        }
        try tls(row, node)?.apply(to: node)
        if let transport = row.obj("transport") { try self.transport(transport, row).apply(to: node) }
        multiplex(node, row.obj("multiplex"))
        return node
    }

    /// Reaches the user's own network, and the internet only through an exit node.
    private static func tailscale(_ row: Fields, _ name: String) throws -> ProxyNode {
        let node = ProxyNode(name, .tailscale)
        // Without a key the core waits for a browser sign-in that Weave cannot show.
        try node.require("auth-key", row.text("auth_key"), "Tailscale 节点缺少 auth key")
        node.set("control-url", row.text("control_url"))
        node.set("hostname", row.text("hostname"))
        node.set("exit-node", row.text("exit_node"))
        if row.flag("ephemeral") { node.set("ephemeral", .bool(true)) }
        if row.flag("accept_routes") { node.set("accept-routes", .bool(true)) }
        if row.flag("exit_node_allow_lan_access") { node.set("exit-node-allow-lan-access", .bool(true)) }
        return node
    }

    private static func tls(_ row: Fields, _ node: ProxyNode) throws -> TLSSettings? {
        guard let tls = row.obj("tls"), tls.flag("enabled") else { return nil }
        // The core can only verify against the public authorities, so these nodes could never connect.
        if !tls.flag("insecure") && (tls["certificate"] != nil || tls["certificate_public_key_sha256"] != nil) {
            throw node.reject(.option, unsupportedTransport)
        }
        let reality = tls.obj("reality").flatMap { $0.text("enabled") == "false" ? nil : $0 }
        let utls = tls.obj("utls").flatMap { $0.text("enabled") == "false" ? nil : $0 }
        let ech = tls.obj("ech").flatMap { $0.flag("enabled") ? $0 : nil }
        var settings = TLSSettings()
        settings.serverName = tls.text("server_name")
        settings.alpn = tls.strings("alpn")
        settings.insecure = tls.flag("insecure")
        settings.clientFingerprint = utls.map { $0.text("fingerprint") ?? TLSSettings.defaultBrowser }
        settings.reality = reality.map { ($0.text("public_key") ?? "", $0.text("short_id")) }
        settings.ech = ech.map { block in
            let joined = pem(block, "config")?.split(separator: "\n").filter { !$0.contains("-----") }.joined()
            return joined?.isEmpty == false ? joined! : "+"
        }
        settings.clientCertificate = pem(tls, "client_certificate")
        settings.clientKey = pem(tls, "client_key")
        return settings
    }

    /// A PEM block is written either as one string or as a list of its lines.
    private static func pem(_ row: Fields, _ key: String) -> String? {
        if case let .list(lines) = row[key] {
            let text = lines.compactMap { $0.string ?? $0.text }.joined(separator: "\n")
            return text.contains(where: { !$0.isWhitespace }) ? text : nil
        }
        return row.text(key)
    }

    private static func transport(_ settings: Fields, _ row: Fields) -> Transport {
        let tls = row.obj("tls")?.flag("enabled") == true
        let name = settings.text("type")
        // sing-box speaks HTTP/2 over TLS and HTTP/1.1 without it under the same name.
        var transport = Transport(kind: name == "http" && !tls ? .http : Transport.kind(of: name))
        transport.path = settings.text("path")
        transport.hosts = settings.strings("host")
        transport.headers = settings.obj("headers")?.headers() ?? Fields()
        transport.serviceName = settings.text("service_name")
        transport.method = settings.text("method")
        transport.earlyData = settings.int("max_early_data")
        transport.earlyDataHeader = settings.text("early_data_header_name")
        return transport
    }

    private static func multiplex(_ node: ProxyNode, _ settings: Fields?) {
        guard let settings, settings.flag("enabled") else { return }
        var options: Fields = [
            "enabled": true,
            "protocol": .string(settings.text("protocol") ?? "h2mux"),
            "max-connections": NodeValue(settings.int("max_connections")),
            "min-streams": NodeValue(settings.int("min_streams")),
            "max-streams": NodeValue(settings.int("max_streams")),
        ]
        if settings.flag("padding") { options["padding"] = true }
        if let brutal = settings.obj("brutal"), brutal.flag("enabled") {
            options["brutal-opts"] = .map(["enabled": true, "up": NodeValue(brutal.text("up_mbps")), "down": NodeValue(brutal.text("down_mbps"))])
        }
        node.set("smux", .map(options))
    }

    private static func wireGuard(_ row: Fields, _ name: String) throws -> ProxyNode {
        // Since 1.11 WireGuard is an endpoint with peers[].address; before that an outbound.
        let listed = row.objects("peers")
        let peers = (listed.isEmpty ? [row] : listed).map { peer in
            WireGuard.Peer(
                server: listed.isEmpty ? peer.text("server") : peer.text("address") ?? peer.text("server"),
                port: peer.int("port", "server_port"),
                publicKey: peer.text("public_key", "peer_public_key") ?? row.text("peer_public_key"),
                presharedKey: peer.text("pre_shared_key") ?? row.text("pre_shared_key"),
                reserved: WireGuard.reserved(peer["reserved"] ?? row["reserved"]),
                allowed: peer.strings("allowed_ips"),
                keepAlive: peer.int("persistent_keepalive_interval"))
        }
        return try WireGuard.node(name, WireGuard.Settings(
            privateKey: row.text("private_key") ?? "", addresses: row.strings("address", "local_address"),
            peers: peers, mtu: row.int("mtu")))
    }
}

/// `outbounds` of V2Ray and Xray configurations, also as a list of complete configurations.
enum XrayReader {
    private static let local: Set<String> = ["freedom", "blackhole", "dns", "loopback"]

    static func matches(_ root: Fields) -> Bool {
        root.objects("outbounds").contains { $0.text("protocol") != nil } || root.obj("outbound")?.text("protocol") != nil
    }

    static func read(_ roots: [Fields]) throws -> ConvertedNodes {
        var collector = NodeCollector()
        for root in roots {
            var outbounds = root.objects("outbounds")
            if outbounds.isEmpty { outbounds = [root.obj("outbound")].compactMap { $0 } }
            // Every configuration of such a list has the same tags; its remark is the node's name.
            let remark = root.text("remarks", "remark", "ps")
            for (index, outbound) in outbounds.enumerated() {
                let proto = outbound.text("protocol")?.lowercased() ?? ""
                if local.contains(proto) { continue }
                let tag = outbound.text("tag")
                let name: String = if let remark {
                    index == 0 || tag == nil || tag == "proxy" ? remark : "\(remark) \(tag!)"
                } else {
                    tag ?? "\(proto) 节点 \(index + 1)"
                }
                try collector.collect(name) {
                    let converted = try convert(outbound, proto, name)
                    // Outbounds that only fragment or bind locally are not needed to reach the server.
                    let next = outbound.obj("streamSettings")?.obj("sockopt")?.text("dialerProxy")
                        ?? outbound.obj("proxySettings")?.text("tag")
                    let via = next.flatMap { tag -> String? in
                        guard remark == nil, outbounds.contains(where: {
                            $0.text("tag") == tag && !local.contains($0.text("protocol")?.lowercased() ?? "")
                        }) else { return nil }
                        return tag
                    }
                    for node in converted { node.set("dialer-proxy", via) }
                    return converted
                }
            }
        }
        return try collector.finish("V2Ray 中没有可转换的代理出站")
    }

    private static func convert(_ outbound: Fields, _ proto: String, _ name: String) throws -> [ProxyNode] {
        guard let settings = outbound.obj("settings") else { throw NodeRejected(.incomplete, "%@ 缺少 V2Ray settings", name) }
        if proto == "wireguard" { return [try wireGuard(settings, name)] }
        let type: CoreProtocol
        switch proto {
        case "shadowsocks", "shadowsocks-2022": type = .shadowsocks
        case "socks": type = .socks5
        case "http": type = .http
        case "vmess": type = .vmess
        case "vless": type = .vless
        case "trojan": type = .trojan
        case "hysteria": type = .hysteria2
        default: throw NodeRejected(.unknownProtocol, "V2Ray %@ 出站暂不支持安全转换", proto)
        }
        // Newer Xray also accepts the single server's fields directly inside settings.
        var servers = settings.objects("vnext")
        if servers.isEmpty { servers = settings.objects("servers") }
        if servers.isEmpty { servers = [settings].filter { $0.text("address") != nil } }
        guard !servers.isEmpty else { throw NodeRejected(.incomplete, "%@ 缺少服务器列表", name) }
        // Xray balances over several servers or users. As separate nodes none of them is lost.
        let pairs = servers.flatMap { server -> [(Fields, Fields)] in
            let users = server.objects("users")
            return (users.isEmpty ? [server] : users).map { (server, $0) }
        }
        return try pairs.enumerated().map { index, pair in
            try node(pairs.count == 1 ? name : "\(name) \(index + 1)", type, pair.0, pair.1, outbound)
        }
    }

    private static func node(_ name: String, _ type: CoreProtocol, _ server: Fields, _ user: Fields, _ outbound: Fields) throws -> ProxyNode {
        let node = ProxyNode(name, type)
        try node.endpoint(server.text("address"), server.int("port"))
        let stream = outbound.obj("streamSettings") ?? Fields()
        switch type {
        case .vmess:
            try node.require("uuid", user.text("id"), "%@ 缺少 UUID", node.name)
            node.set("alterId", user.int("alterId") ?? 0)
            node.set("cipher", vmessCipher(user.text("security")))
            if user.text("experiments")?.contains("AuthenticatedLength") == true { node.set("authenticated-length", .bool(true)) }
        case .vless:
            try node.require("uuid", user.text("id"), "%@ 缺少 UUID", node.name)
            node.set("encryption", user.text("encryption").flatMap { TLSSettings.isOff($0) ? nil : $0 })
            node.set("flow", flow(user.text("flow")))
        case .trojan:
            try node.require("password", server.text("password") ?? user.text("password"), "%@ 缺少密码", node.name)
        case .shadowsocks:
            try Shadowsocks.credentials(node, server.text("method"), server.text("password"))
            if server.flag("uot") {
                node.set("udp-over-tcp", .bool(true))
                node.set("udp-over-tcp-version", server.int("UoTVersion", "uotVersion") ?? 2)
            }
        case .hysteria2:
            let options = stream.obj("hysteriaSettings") ?? Fields()
            if (options.int("version") ?? 2) != 2 { throw node.reject(.option, unsupportedTransport) }
            node.set("password", options.text("auth"))
            node.set("up", options.text("up"))
            node.set("down", options.text("down"))
        default:
            node.set("username", user.text("user"))
            node.set("password", user.text("pass"))
        }
        try tls(stream)?.apply(to: node)
        if type == .hysteria2 { return node }
        try transport(stream, node).apply(to: node)
        return node
    }

    /// Also used for the download half of XHTTP, which carries its own stream settings.
    static func tls(_ stream: Fields) throws -> TLSSettings? {
        let security = stream.text("security")?.lowercased()
        if TLSSettings.isOff(security) { return nil }
        let isReality = security == "reality"
        let settings = stream.obj(isReality ? "realitySettings" : "tlsSettings") ?? stream.obj("xtlsSettings") ?? Fields()
        guard ["tls", "xtls", "reality"].contains(security) else { throw NodeRejected(.option, unsupportedTransport) }
        let insecure = settings.flag("allowInsecure")
        if !insecure && settings.objects("certificates").contains(where: { $0.text("usage")?.hasPrefix("verify") == true }) {
            throw NodeRejected(.option, unsupportedTransport)
        }
        var result = TLSSettings()
        result.serverName = settings.text("serverName")
        result.alpn = settings.strings("alpn")
        result.insecure = insecure
        result.clientFingerprint = settings.text("fingerprint")
        result.certificatePin = settings.strings("pinnedPeerCertSha256").first
        // Recent releases call the public key "password" on the client side.
        result.reality = isReality ? (settings.text("publicKey", "password") ?? "", settings.text("shortId")) : nil
        result.ech = settings.text("echConfigList")
        return result
    }

    private static func transport(_ stream: Fields, _ node: ProxyNode) throws -> Transport {
        let tcp = (stream.obj("tcpSettings") ?? stream.obj("rawSettings"))?.obj("header")
        let kind = Transport.kind(of: stream.text("network", "method"), header: tcp?.text("type"))
        let found: Fields? = switch kind {
        case .tcp: nil
        case .http: tcp?.obj("request")
        case .h2: stream.obj("httpSettings")
        case .webSocket: stream.obj("wsSettings")
        case .httpUpgrade: stream.obj("httpupgradeSettings")
        case .grpc: stream.obj("grpcSettings")
        case .xhttp: stream.obj("xhttpSettings") ?? stream.obj("splithttpSettings")
        case .kcp: stream.obj("kcpSettings")
        case .quic, .unknown: nil
        }
        if kind == .tcp { return Transport(kind: .tcp) }
        let settings = found ?? Fields()
        var transport = Transport(kind: kind)
        transport.path = settings.text("path") ?? settings.strings("path").joined(separator: ",")
        transport.hosts = settings.strings("host")
        transport.headers = settings.obj("headers")?.headers() ?? Fields()
        transport.serviceName = settings.text("serviceName")
        transport.method = settings.text("method")
        transport.earlyData = settings.int("maxEarlyData")
        transport.earlyDataHeader = settings.text("earlyDataHeaderName")
        transport.seed = settings.text("seed")
        transport.header = settings.obj("header")?.text("type")
        if kind == .xhttp {
            var merged = settings
            merged.merge(settings.obj("extra") ?? Fields())
            transport.xhttp = try XHTTPOptions.read(merged, node)
        }
        return transport
    }

    private static func wireGuard(_ settings: Fields, _ name: String) throws -> ProxyNode {
        let peers = settings.objects("peers").map { peer -> WireGuard.Peer in
            let (host, port) = ShareLink.splitAuthority(peer.text("endpoint") ?? "")
            return WireGuard.Peer(server: host, port: port.flatMap { Int($0) }, publicKey: peer.text("publicKey"),
                                  presharedKey: peer.text("preSharedKey"), reserved: WireGuard.reserved(settings["reserved"]),
                                  allowed: peer.strings("allowedIPs"), keepAlive: peer.int("keepAlive"))
        }
        return try WireGuard.node(name, WireGuard.Settings(
            privateKey: settings.text("secretKey") ?? "", addresses: settings.strings("address"),
            peers: peers, mtu: settings.int("mtu")))
    }
}

/// SIP008 online configuration: `servers`, or the bare list written by older generators.
enum SIP008Reader {
    static func servers(_ root: NodeValue) -> [Fields]? {
        let list: [Fields]? = switch root {
        case let .map(fields): fields.objects("servers")
        case let .list(items): items.compactMap(\.fields)
        default: nil
        }
        guard let list, list.contains(where: { $0.text("server") != nil && $0.text("method") != nil }) else { return nil }
        return list
    }

    static func read(_ servers: [Fields]) throws -> ConvertedNodes {
        var collector = NodeCollector()
        for (index, row) in servers.enumerated() {
            let name = row.text("remarks", "remark", "name") ?? "ss 节点 \(index + 1)"
            try collector.collect(name) {
                let node = ProxyNode(name, .shadowsocks)
                try node.endpoint(row.text("server"), row.int("server_port", "port"))
                try Shadowsocks.credentials(node, row.text("method"), row.text("password"))
                if let plugin = row.text("plugin") { try Shadowsocks.plugin(node, plugin, row.text("plugin_opts") ?? "") }
                return [node]
            }
        }
        return try collector.finish("未识别到受支持的节点或配置")
    }
}
