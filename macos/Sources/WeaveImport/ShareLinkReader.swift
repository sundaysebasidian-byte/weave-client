import Foundation

/// Lists of share links, one per line. `converters` is the complete list of understood schemes.
enum ShareLinkReader {
    private static func converter(_ scheme: String) -> ((ShareLink) throws -> [ProxyNode])? {
        switch scheme {
        case "ss": { [try shadowsocks($0)] }
        case "ssr": { [try shadowsocksR($0)] }
        case "vmess": { [try vmess($0)] }
        case "vless": { [try vless($0)] }
        case "trojan", "trojan-go": { [try trojan($0)] }
        case "anytls": { [try anyTLS($0)] }
        case "hysteria", "hy": { [try hysteria($0)] }
        case "hysteria2", "hy2": { [try hysteria2($0)] }
        case "tuic": { [try tuic($0)] }
        case "wireguard", "wg": { [try wireGuard($0)] }
        case "socks", "socks5", "socks5h": { [try socks($0)] }
        case "http", "https": { [try http($0)] }
        case "snell": { [try snell($0)] }
        case "ssh": { [try ssh($0)] }
        case "mierus": { try mieru($0) }
        default: nil
        }
    }

    /// `https://` alone is far more often a web address than a node.
    private static let listSchemes: Set<String> = [
        "ss", "ssr", "vmess", "vless", "trojan", "trojan-go", "anytls", "hysteria", "hy", "hysteria2", "hy2", "tuic",
        "wireguard", "wg", "socks", "socks5", "socks5h", "http", "snell", "ssh", "mierus",
    ]
    private static let metadata = ["status=", "remarks=", "max=", "expire=", "group="]

    static func looksLikeList(_ text: String) -> Bool {
        text.contains("://") && text.split(whereSeparator: \.isNewline).contains {
            ShareLink.scheme(of: $0.trimmingCharacters(in: .whitespaces)).map(listSchemes.contains) == true
        }
    }

    static func read(_ text: String) throws -> ConvertedNodes {
        var collector = NodeCollector()
        for raw in text.split(whereSeparator: \.isNewline) {
            var line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.hasPrefix("\u{FEFF}") { line.removeFirst() }
            // Comments, separators and the panel's own status lines are not nodes.
            let lower = line.lowercased()
            if line.isEmpty || line.hasPrefix("#") || line.hasPrefix(";") || line.hasPrefix("//")
                || metadata.contains(where: lower.hasPrefix) { continue }
            for part in split(line) { try collect(part.trimmingCharacters(in: .whitespaces), &collector) }
        }
        return try collector.finish("未识别到受支持的节点或配置")
    }

    /// Several links on one line are separated by spaces; labels may contain spaces themselves.
    private static func split(_ line: String) -> [String] {
        guard let first = line.range(of: "://"), let last = line.range(of: "://", options: .backwards), first != last else { return [line] }
        var parts: [String] = []
        var start = line.startIndex
        var index = line.startIndex
        while index < line.endIndex {
            if line[index].isWhitespace {
                var next = index
                while next < line.endIndex, line[next].isWhitespace { next = line.index(after: next) }
                if let scheme = ShareLink.scheme(of: line[next...]), scheme != "http", listSchemes.contains(scheme) {
                    parts.append(String(line[start..<index]))
                    start = next
                }
                index = next
            } else {
                index = line.index(after: index)
            }
        }
        parts.append(String(line[start...]))
        return parts
    }

    private static func collect(_ line: String, _ collector: inout NodeCollector) throws {
        guard let link = ShareLink(line) else {
            // Never repeat the text of an unreadable line: it may well contain a password.
            collector.skip(nil, .malformed, ImportFailure("节点地址格式无效，未导入任何节点"))
            return
        }
        let label = link.label.contains(where: { !$0.isWhitespace }) ? link.label : link.scheme
        guard let convert = converter(link.scheme) else {
            collector.skip(label, .unknownProtocol, ImportFailure("订阅包含暂不支持的节点协议，未导入任何节点"))
            return
        }
        try collector.collect(label) {
            let nodes = try convert(link)
            // Respect an explicit TCP-only export without enabling UDP on any other protocol.
            if link.query["udp"]?.string == "0" { for node in nodes where node.proto.udpSwitch { node.set("udp", .bool(false)) } }
            return nodes
        }
    }

    private static func node(_ link: ShareLink, _ proto: CoreProtocol, name: String? = nil, defaultPort: Int? = nil) throws -> ProxyNode {
        let node = ProxyNode(name ?? link.name, proto)
        try node.endpoint(link.host, link.port ?? (link.portText == nil ? defaultPort : nil))
        return node
    }

    private static func shadowsocks(_ link: ShareLink) throws -> ProxyNode {
        let name = link.name
        var host = link.host
        var port = link.portText
        let login: String
        if let info = link.userInfo {
            login = info.contains(":") ? link.user : decodeBase64Text(info) ?? link.user
        } else {
            // The form before SIP002 encodes everything, including the address.
            var body = String(link.body.prefix { $0 != "?" })
            while body.hasSuffix("/") { body.removeLast() }
            let decoded = decodeBase64Text(body) ?? ""
            guard let at = decoded.lastIndex(of: "@") else { throw NodeRejected(.incomplete, "%@ 缺少加密方式或密码", name) }
            login = String(decoded[..<at])
            var address = String(decoded[decoded.index(after: at)...])
            while address.hasSuffix("/") { address.removeLast() }
            (host, port) = ShareLink.splitAuthority(address)
        }
        let node = ProxyNode(name, .shadowsocks)
        try node.endpoint(host, port.flatMap { Int($0) })
        let parts = login.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
        try Shadowsocks.credentials(node, parts.count > 1 ? String(parts[0]) : "", parts.count > 1 ? String(parts[1]) : "")
        if link.query.flag("uot", "udp-over-tcp") { node.set("udp-over-tcp", .bool(true)) }
        if let plugin = link.query.text("plugin") { try Shadowsocks.plugin(node, plugin) }
        // Shadowrocket puts the same settings into its own Base64 JSON parameter.
        if let encoded = link.query.text("shadow-tls") {
            guard let options = decodeBase64Text(encoded).flatMap(jsonOrNil) else { throw node.reject(.option, unsupportedPlugin) }
            try Shadowsocks.shadowTLS(node, options.text("host"), options.text("password"), options.int("version"))
        }
        return node
    }

    private static func shadowsocksR(_ link: ShareLink) throws -> ProxyNode {
        guard let decoded = decodeBase64Text(link.body) else { throw NodeRejected(.malformed, "SSR 节点参数不是有效 Base64") }
        // The address may be IPv6, so the five fixed fields are counted from the end.
        var head = decoded.components(separatedBy: "/?")[0]
        head = String(head.prefix { $0 != "?" })
        while head.hasSuffix("/") { head.removeLast() }
        let parts = head.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        guard parts.count >= 6 else { throw NodeRejected(.incomplete, "SSR 节点字段不完整") }
        let fixed = Array(parts.suffix(5))
        // The format Base64-encodes every query value; keep a plain value written by a lax generator.
        let raw = decoded.firstIndex(of: "?").map { String(decoded[decoded.index(after: $0)...]) } ?? ""
        let query = readQuery(raw, key: { $0.lowercased() }, value: {
            let plain = percentDecode($0, form: true)
            return decodeBase64Text(plain.replacingOccurrences(of: " ", with: "+")) ?? plain
        })
        let label = link.label.contains(where: { !$0.isWhitespace }) ? link.label : query["remarks"]?.string ?? ""
        let node = ProxyNode(label.contains(where: { !$0.isWhitespace }) ? label : "ssr 节点", .shadowsocksR)
        try node.endpoint(parts.dropLast(5).joined(separator: ":"), Int(fixed[0]))
        node.set("protocol", fixed[1])
        node.set("cipher", Shadowsocks.cipher(fixed[2]))
        node.set("obfs", fixed[3])
        node.set("password", decodeBase64Text(fixed[4]) ?? fixed[4])
        node.set("protocol-param", query["protoparam"]?.string)
        node.set("obfs-param", query["obfsparam"]?.string)
        return node
    }

    private static func vmess(_ link: ShareLink) throws -> ProxyNode {
        // v2rayN: Base64 of a JSON object. A JSON body is recognizable even when decoding goes wrong.
        let decoded = link.userInfo == nil ? decodeBase64Text(link.body) : nil
        if let decoded, decoded.drop(while: \.isWhitespace).hasPrefix("{") { return try vmessJSON(link, decoded) }
        if link.userInfo != nil { return try vmessStandard(link) }
        // Shadowrocket: Base64 of cipher:uuid@host:port, options in the query.
        guard let address = decodeBase64Text(String(link.body.prefix { $0 != "?" })) else {
            throw NodeRejected(.malformed, "VMess 节点参数不是有效 Base64 JSON")
        }
        return try vmessShadowrocket(link, address)
    }

    private static func vmessJSON(_ link: ShareLink, _ text: String) throws -> ProxyNode {
        guard let json = jsonOrNil(text) else { throw NodeRejected(.malformed, "VMess 节点参数不是有效 Base64 JSON") }
        let label = link.label.contains(where: { !$0.isWhitespace }) ? link.label : json.text("ps", "remark") ?? ""
        let node = ProxyNode(label.contains(where: { !$0.isWhitespace }) ? label : "vmess 节点", .vmess)
        try node.endpoint(json.text("add"), json.int("port"))
        try vmessUser(node, json.text("id"), json.int("aid"), json.text("scy", "security"))
        if !TLSSettings.isOff(json.text("tls")) {
            var tls = TLSSettings()
            tls.serverName = json.text("sni", "peer")
            tls.alpn = json.strings("alpn")
            tls.insecure = json.flag("allowInsecure", "insecure", "skip-cert-verify")
            tls.clientFingerprint = json.text("fp")
            tls.certificatePin = json.text("pcs")
            tls.reality = json.text("pbk").map { ($0, json.text("sid")) }
            try tls.apply(to: node)
        }
        // "type" is the header disguise here, and "path" doubles as service name and seed.
        var transport = Transport(kind: Transport.kind(of: json.text("net"), header: json.text("type")))
        transport.path = json.text("path")
        transport.hosts = [json.text("host")].compactMap { $0 }
        transport.serviceName = json.text("path")
        transport.seed = json.text("path")
        transport.header = json.text("type")
        try transport.apply(to: node)
        return node
    }

    /// The common VMess/VLESS form, https://github.com/XTLS/Xray-core/discussions/716.
    private static func vmessStandard(_ link: ShareLink) throws -> ProxyNode {
        let vmess = try node(link, .vmess)
        let (first, second) = link.login()
        // A much older draft put the transport in front: vmess://ws+tls:uuid-0@host:port.
        let old = second.flatMap(uuidAndAlterID)
        try vmessUser(vmess, old?.0 ?? first, old?.1, link.query.text("encryption"))
        if old != nil, link.query["type"] == nil {
            if first.contains("+tls") {
                var tls = TLSSettings()
                tls.serverName = link.query.text("tlsservername", "sni")
                try tls.apply(to: vmess)
            }
            let kind = Transport.kind(of: String(first.prefix { $0 != "+" }))
            try transport(vmess, link.query, kind: kind).apply(to: vmess)
        } else {
            try tls(link.query, required: false)?.apply(to: vmess)
            try transport(vmess, link.query).apply(to: vmess)
        }
        packetEncoding(vmess, link.query.text("packetencoding"))
        return vmess
    }

    private static func uuidAndAlterID(_ value: String) -> (String, Int)? {
        guard value.count > 37 else { return nil }
        let uuid = value.prefix(36)
        let rest = value.dropFirst(36)
        guard uuid.allSatisfy({ $0.isHexDigit || $0 == "-" }), rest.hasPrefix("-"),
              rest.dropFirst().allSatisfy(\.isNumber), let alter = Int(rest.dropFirst()) else { return nil }
        return (String(uuid), alter)
    }

    private static func vmessShadowrocket(_ link: ShareLink, _ address: String) throws -> ProxyNode {
        let query = link.query
        let at = address.lastIndex(of: "@")
        let label = link.label.contains(where: { !$0.isWhitespace }) ? link.label : query.text("remarks", "remark") ?? ""
        let (host, port) = ShareLink.splitAuthority(at.map { String(address[address.index(after: $0)...]) } ?? address)
        let node = ProxyNode(label.contains(where: { !$0.isWhitespace }) ? label : "vmess 节点", .vmess)
        try node.endpoint(host, port.flatMap { Int($0) })
        let login = at.map { String(address[..<$0]) } ?? ""
        let pieces = login.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
        try vmessUser(node, pieces.count > 1 ? String(pieces[1]) : login, query.int("alterid", "aid"),
                      pieces.count > 1 ? String(pieces[0]) : "")
        if query.flag("tls") {
            var tls = TLSSettings()
            tls.serverName = query.text("peer", "sni")
            tls.insecure = query.flag("allowinsecure")
            tls.alpn = query.strings("alpn")
            try tls.apply(to: node)
        }
        let obfs = query.text("obfs")
        let parameter = query.text("obfsparam")
        let header = parameter.flatMap { $0.drop(while: \.isWhitespace).hasPrefix("{") ? jsonOrNil($0)?.headers() : nil }
        var transport = Transport(kind: obfs == "http" ? .http : Transport.kind(of: obfs))
        transport.path = query.text("path")
        transport.serviceName = query.text("path")
        transport.headers = header ?? Fields()
        transport.hosts = header == nil ? [parameter].compactMap { $0 } : []
        try transport.apply(to: node)
        return node
    }

    private static func vless(_ link: ShareLink) throws -> ProxyNode {
        let vless = try node(link, .vless)
        try vless.require("uuid", link.login().0, "%@ 缺少 UUID", vless.name)
        vless.set("encryption", link.query.text("encryption").flatMap { TLSSettings.isOff($0) ? nil : $0 })
        vless.set("flow", flow(link.query.text("flow")))
        try tls(link.query, required: false)?.apply(to: vless)
        try transport(vless, link.query).apply(to: vless)
        packetEncoding(vless, link.query.text("packetencoding"))
        return vless
    }

    private static func trojan(_ link: ShareLink) throws -> ProxyNode {
        let trojan = try node(link, .trojan)
        try trojan.require("password", link.user, "%@ 缺少密码", trojan.name)
        try tls(link.query, required: true)?.apply(to: trojan)
        let query = link.query
        // trojan-go writes its Shadowsocks layer as ss;method;password.
        if let encryption = query.text("encryption"), encryption.lowercased().hasPrefix("ss;") {
            let parts = encryption.split(separator: ";", maxSplits: 2, omittingEmptySubsequences: false).map(String.init)
            trojan.set("ss-opts", .map([
                "enabled": true,
                "method": NodeValue(parts.count > 1 ? parts[1] : nil),
                "password": NodeValue(parts.count > 2 ? parts[2] : nil),
            ]))
        }
        if query.flag("ws") {
            var transport = Transport(kind: .webSocket)
            transport.path = query.text("wspath", "path")
            transport.hosts = [query.text("host")].compactMap { $0 }
            try transport.apply(to: trojan)
        } else {
            try transport(trojan, query).apply(to: trojan)
        }
        return trojan
    }

    private static func anyTLS(_ link: ShareLink) throws -> ProxyNode {
        let anytls = try node(link, .anytls, defaultPort: 443)
        let (first, second) = link.login()
        try anytls.require("password", second ?? first, "AnyTLS 节点缺少密码")
        try tls(link.query, required: true)?.apply(to: anytls)
        return anytls
    }

    private static func hysteria(_ link: ShareLink) throws -> ProxyNode {
        let node = ProxyNode(link.name, .hysteria)
        let query = link.query
        try ports(node, link, query.text("mport"))
        let login = link.userInfo.map { _ -> String in
            let (first, second) = link.login()
            return second ?? first
        }
        node.set("auth-str", query.text("auth") ?? login)
        node.set("protocol", query.text("protocol"))
        // The core has no default for the bandwidth and refuses the node without it.
        node.set("up", query.text("upmbps", "up") ?? Hysteria.defaultUp)
        node.set("down", query.text("downmbps", "down") ?? Hysteria.defaultDown)
        // The disguise is called obfs=xplus and its password obfsParam.
        node.set("obfs", query.text("obfsparam", "obfs-password") ?? query.text("obfs").flatMap {
            $0.lowercased() == "xplus" || TLSSettings.isOff($0) ? nil : $0
        })
        try tls(query, required: true)?.apply(to: node)
        return node
    }

    private static func hysteria2(_ link: ShareLink) throws -> ProxyNode {
        let node = ProxyNode(link.name, .hysteria2)
        let query = link.query
        try ports(node, link, query.text("mport"))
        let user = link.user
        node.set("password", user.contains(where: { !$0.isWhitespace }) ? user : query.text("auth", "password") ?? "")
        try Hysteria.obfs(node, query.text("obfs"), query.text("obfs-password", "obfsparam"))
        node.set("up", query.text("up", "upmbps"))
        node.set("down", query.text("down", "downmbps"))
        node.set("hop-interval", query.text("hop-interval", "hopinterval", "hop_interval").map { $0.hasSuffix("s") ? String($0.dropLast()) : $0 })
        try tls(query, required: true)?.apply(to: node)
        return node
    }

    /// `host:443`, `host:443,5000-6000`, `host:5000-6000` or nothing at all, which means 443.
    private static func ports(_ node: ProxyNode, _ link: ShareLink, _ separate: String?) throws {
        let written = link.portText
        let range = written.flatMap { $0.contains(",") || $0.contains("-") ? $0 : nil }
        let hopping = range ?? separate
        var firstHop: Int?
        if let hopping {
            guard let first = firstHoppingPort(hopping) else { throw node.reject(.incomplete, "%@ 缺少端口", node.name) }
            firstHop = first
        }
        let port: Int? = written == nil ? 443 : (range != nil ? firstHop : link.port)
        try node.endpoint(link.host, port)
        node.set("ports", hopping)
    }

    // The core ignores the base port when hopping is configured. An unreadable suffix must not
    // silently turn a hopping node into an ordinary endpoint.
    private static func firstHoppingPort(_ text: String) -> Int? {
        var first: Int?
        for item in text.split(separator: ",", omittingEmptySubsequences: false) {
            let bounds = item.split(separator: "-", omittingEmptySubsequences: false)
            guard (1...2).contains(bounds.count) else { return nil }
            let numbers = bounds.map { part -> Int? in
                guard (1...5).contains(part.utf8.count), part.utf8.allSatisfy({ (48...57).contains($0) }),
                      let value = Int(part), (1...65535).contains(value) else { return nil }
                return value
            }
            guard let start = numbers[0] else { return nil }
            if numbers.count == 2 { guard let end = numbers[1], end >= start else { return nil } }
            if first == nil { first = start }
        }
        return first
    }

    private static func tuic(_ link: ShareLink) throws -> ProxyNode {
        let tuic = try node(link, .tuic)
        let query = link.query
        let (first, second) = link.login()
        let password = second ?? query.text("password")
        let blank = password?.contains(where: { !$0.isWhitespace }) != true
        if (blank && query.text("version") == "4") || (second == nil && query.text("token") != nil) {
            try tuic.require("token", query.text("token") ?? first, "TUIC 节点缺少 UUID 或密码")
        } else {
            try tuic.require("uuid", first, "TUIC 节点缺少 UUID 或密码")
            try tuic.require("password", password, "TUIC 节点缺少 UUID 或密码")
        }
        tuic.set("congestion-controller", query.text("congestion_control", "congestion-controller", "congestion"))
        tuic.set("udp-relay-mode", query.text("udp_relay_mode", "udp-relay-mode"))
        if query.flag("disable_sni") { tuic.set("disable-sni", .bool(true)) }
        if query.flag("reduce_rtt", "zero_rtt_handshake") { tuic.set("reduce-rtt", .bool(true)) }
        try tls(query, required: true)?.apply(to: tuic)
        return tuic
    }

    private static func wireGuard(_ link: ShareLink) throws -> ProxyNode {
        let query = link.query
        let user = link.user
        let key = user.contains(where: { !$0.isWhitespace }) ? user : query.text("privatekey", "private-key", "private_key") ?? ""
        let peer = WireGuard.Peer(
            server: link.host, port: link.port,
            publicKey: query.text("publickey", "public-key", "public_key", "peer_public_key"),
            presharedKey: query.text("presharedkey", "preshared-key", "pre-shared-key", "pre_shared_key", "psk"),
            reserved: WireGuard.reserved(query["reserved"]),
            keepAlive: query.int("keepalive", "persistentkeepalive"))
        return try WireGuard.node(link.name, WireGuard.Settings(
            privateKey: key, addresses: query.strings("address", "ip", "local_address"), peers: [peer],
            mtu: query.int("mtu"), dns: query.strings("dns")))
    }

    private static func socks(_ link: ShareLink) throws -> ProxyNode {
        let socks = try node(link, .socks5)
        login(socks, link)
        return socks
    }

    private static func http(_ link: ShareLink) throws -> ProxyNode {
        let http = try node(link, .http, defaultPort: link.scheme == "https" ? 443 : nil)
        login(http, link)
        try tls(link.query, required: link.scheme == "https" || link.query.flag("tls"))?.apply(to: http)
        return http
    }

    private static func login(_ node: ProxyNode, _ link: ShareLink) {
        let (user, password) = link.login()
        node.set("username", user)
        node.set("password", password)
    }

    private static func snell(_ link: ShareLink) throws -> ProxyNode {
        let snell = try node(link, .snell)
        let query = link.query
        let user = link.user
        try snell.require("psk", user.contains(where: { !$0.isWhitespace }) ? user : query.text("psk") ?? "", "%@ 缺少密码", snell.name)
        let version = query.int("version")
        snell.set("version", version)
        // Versions 1 and 2 cannot carry UDP and the core refuses the combination.
        if let version, version >= 3 { snell.set("udp", .bool(true)) }
        if let obfs = query.text("obfs"), !TLSSettings.isOff(obfs) {
            snell.set("obfs-opts", .map(["mode": .string(obfs), "host": NodeValue(query.text("obfs-host", "host"))]))
        }
        return snell
    }

    private static func ssh(_ link: ShareLink) throws -> ProxyNode {
        let ssh = try node(link, .ssh, defaultPort: 22)
        let (user, password) = link.login()
        try ssh.require("username", user, "%@ 缺少密码", ssh.name)
        ssh.set("password", password)
        let key = link.query.text("privatekey", "private-key", "pk").map { value in
            decodeBase64Text(value).flatMap { $0.contains("PRIVATE KEY") ? $0 : nil } ?? value
        }
        ssh.set("private-key", key)
        ssh.set("host-key", NodeValue(link.query.strings("hostkey", "host-key")))
        return ssh
    }

    /// One link lists several port and transport pairs, and each is a node for the core.
    private static func mieru(_ link: ShareLink) throws -> [ProxyNode] {
        let pairs = link.rawQuery.split(separator: "&").map { part -> (String, String) in
            let pieces = part.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            return (percentDecode(String(pieces[0])), pieces.count > 1 ? percentDecode(String(pieces[1])) : "")
        }
        let ports = pairs.filter { $0.0 == "port" }.map(\.1)
        let transports = pairs.filter { $0.0 == "protocol" }.map(\.1)
        let base = link.label.contains(where: { !$0.isWhitespace }) ? link.label : link.query.text("profile") ?? "mieru 节点"
        guard !ports.isEmpty, ports.count == transports.count else { throw NodeRejected(.incomplete, "%@ 缺少端口", base) }
        let (user, password) = link.login()
        return try ports.enumerated().map { index, port in
            let node = ProxyNode(ports.count == 1 ? base : "\(base) \(port)/\(transports[index])", .mieru)
            try node.endpoint(link.host, Int(port.prefix { $0 != "-" }))
            if port.contains("-") {
                node.remove("port")
                node.set("port-range", port)
            }
            node.set("transport", transports[index].uppercased())
            try node.require("username", user, "%@ 缺少密码", node.name)
            try node.require("password", password, "%@ 缺少密码", node.name)
            node.set("multiplexing", link.query.text("multiplexing"))
            node.set("handshake-mode", link.query.text("handshake-mode"))
            node.set("traffic-pattern", link.query.text("traffic-pattern"))
            return node
        }
    }

    /// Returns nil when the link asks for no TLS and the protocol does not imply it.
    private static func tls(_ query: Fields, required: Bool) throws -> TLSSettings? {
        let security = query.text("security")?.lowercased()
        if !required, security != "reality", security?.hasSuffix("tls") != true, !query.flag("tls") { return nil }
        let key = query.text("pbk", "publickey")
        if security == "reality" && key == nil { throw NodeRejected(.incomplete, unsupportedTransport) }
        var tls = TLSSettings()
        tls.serverName = query.text("sni", "peer", "servername")
        tls.alpn = query.strings("alpn")
        tls.insecure = query.flag("allowinsecure", "allow_insecure", "insecure", "skip-cert-verify")
        tls.clientFingerprint = query.text("fp", "fingerprint")
        tls.certificatePin = query.text("pcs", "pinsha256", "hpkp")
        tls.reality = key.map { ($0, query.text("sid", "shortid")) }
        tls.ech = query.text("ech")
        return tls
    }

    private static func transport(_ node: ProxyNode, _ query: Fields, kind: Transport.Kind? = nil) throws -> Transport {
        let kind = kind ?? Transport.kind(of: query.text("type", "network", "net"), header: query.text("headertype"))
        var transport = Transport(kind: kind)
        transport.path = query.text("path")
        transport.hosts = [query.text("host")].compactMap { $0 }
        transport.serviceName = query.text("servicename", "service-name")
        transport.method = query.text("method")
        transport.earlyData = query.int("ed")
        transport.earlyDataHeader = query.text("eh") ?? "Sec-WebSocket-Protocol"
        transport.seed = query.text("seed")
        transport.header = query.text("headertype")
        if kind == .xhttp {
            let extra = query.text("extra").flatMap(jsonOrNil) ?? Fields()
            var options = try XHTTPOptions.read(extra, node)
            if let mode = query.text("mode") ?? extra.text("mode") { options["mode"] = .string(mode) }
            transport.xhttp = options
        }
        return transport
    }

    private static func vmessUser(_ node: ProxyNode, _ uuid: String?, _ alterID: Int?, _ cipher: String?) throws {
        try node.require("uuid", uuid, "%@ 缺少 UUID", node.name)
        // Mihomo requires both fields even when the source format makes them optional.
        node.set("alterId", alterID ?? 0)
        node.set("cipher", vmessCipher(cipher))
    }
}

func jsonOrNil(_ text: String) -> Fields? {
    try? RelaxedJSON.object(text.trimmingCharacters(in: .whitespacesAndNewlines))
}

/// Unknown spellings fall back to automatic selection, which every VMess server accepts.
func vmessCipher(_ value: String?) -> String {
    let name = (value ?? "").trimmingCharacters(in: .whitespaces).lowercased().replacingOccurrences(of: "-ietf-", with: "-")
    return ["none", "zero", "aes-128-cfb", "aes-128-gcm", "chacha20-poly1305"].contains(name) ? name : "auto"
}

func flow(_ value: String?) -> String? {
    guard let name = value?.trimmingCharacters(in: .whitespaces).lowercased(), !TLSSettings.isOff(name) else { return nil }
    return name
}

func packetEncoding(_ node: ProxyNode, _ value: String?) {
    let encoding: String? = switch value?.lowercased() {
    case "xudp": "xudp"
    case "packet", "packetaddr": "packetaddr"
    default: nil
    }
    node.set("packet-encoding", encoding)
}
