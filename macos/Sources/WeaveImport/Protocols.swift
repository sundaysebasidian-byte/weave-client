import Foundation

// Protocol details that several source formats have in common.

enum Shadowsocks {
    static func credentials(_ node: ProxyNode, _ cipher: String?, _ password: String?) throws {
        guard let cipher, cipher.contains(where: { !$0.isWhitespace }) else {
            throw node.reject(.incomplete, "%@ 缺少加密方式或密码", node.name)
        }
        let method = self.cipher(cipher)
        node.set("cipher", method)
        if method == "none" {
            node.set("password", password?.contains(where: { !$0.isWhitespace }) == true ? password : "none")
        } else {
            try node.require("password", password, "%@ 缺少密码", node.name)
        }
    }

    static func cipher(_ value: String) -> String {
        let name = value.trimmingCharacters(in: .whitespaces).lowercased()
        return switch name {
        case "chacha20-poly1305": "chacha20-ietf-poly1305"
        case "xchacha20-poly1305": "xchacha20-ietf-poly1305"
        case "aead_aes_128_gcm": "aes-128-gcm"
        case "aead_aes_256_gcm": "aes-256-gcm"
        case "aead_chacha20_poly1305": "chacha20-ietf-poly1305"
        case "plain", "dummy": "none"
        default: name
        }
    }

    /// SIP003 `name;key=value;flag`. A backslash escapes the next character.
    static func plugin(_ node: ProxyNode, _ specification: String) throws {
        let parts = specification.split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false)
        try plugin(node, String(parts.first ?? ""), parts.count > 1 ? String(parts[1]) : "")
    }

    static func plugin(_ node: ProxyNode, _ plugin: String, _ options: String) throws {
        let name = plugin.trimmingCharacters(in: .whitespaces).lowercased()
        if TLSSettings.isOff(name) { return }
        let values = pluginOptions(options)
        switch name {
        case "obfs-local", "simple-obfs", "obfs":
            node.set("plugin", "obfs")
            node.set("plugin-opts", .map([
                "mode": .string(values["obfs"] ?? values["mode"] ?? "http"),
                "host": NodeValue(values["obfs-host"] ?? values["host"]),
            ]))
        case "v2ray-plugin", "xray-plugin", "gost-plugin":
            // Without a mode the plugin uses WebSocket; QUIC and gRPC have no counterpart in the core.
            if let mode = values["mode"] ?? values["obfs"], mode != "websocket", mode != "ws" {
                throw node.reject(.option, unsupportedPlugin)
            }
            node.set("plugin", name == "gost-plugin" ? name : "v2ray-plugin")
            var result: Fields = [
                "mode": "websocket",
                "host": NodeValue(values["host"] ?? values["obfs-host"]),
                "path": NodeValue(values["path"]),
            ]
            if values["tls"].map(isTrue) == true { result["tls"] = true }
            // Multiplexing is on unless the provider turned it off.
            if let mux = values["mux"] { result["mux"] = .bool(mux != "0" && mux != "false") }
            node.set("plugin-opts", .map(result))
        case "shadow-tls", "shadowtls":
            try shadowTLS(node, values["host"] ?? values["sni"], values["password"] ?? values["passwd"],
                          values["version"].flatMap { Int($0) } ?? [3, 2, 1].first { values["v\($0)"] != nil })
        case "kcptun":
            node.set("plugin", "kcptun")
            var result = Fields()
            for (key, value) in values.sorted(by: { $0.key < $1.key }) {
                result[key] = Int(value).map(NodeValue.int) ?? .string(value)
            }
            node.set("plugin-opts", .map(result))
        default:
            throw node.reject(.option, unsupportedPlugin)
        }
    }

    static func shadowTLS(_ node: ProxyNode, _ host: String?, _ password: String?, _ version: Int?, _ tls: TLSSettings? = nil) throws {
        guard let host, host.contains(where: { !$0.isWhitespace }) else { throw node.reject(.incomplete, unsupportedPlugin) }
        node.set("plugin", "shadow-tls")
        let browser = try tls?.fields(node)["client-fingerprint"]?.string
        node.set("client-fingerprint", browser ?? TLSSettings.defaultBrowser)
        var options: Fields = [
            "host": .string(host), "password": NodeValue(password), "version": .int(version ?? 2),
            "alpn": NodeValue(tls?.alpn ?? []),
        ]
        if tls?.insecure == true { options["skip-cert-verify"] = true }
        node.set("plugin-opts", .map(options))
    }

    private static func pluginOptions(_ text: String) -> [String: String] {
        var result: [String: String] = [:]
        var part = ""
        var key: String?
        func finish() {
            let name = (key ?? part)
            if name.contains(where: { !$0.isWhitespace }) {
                result[name.trimmingCharacters(in: .whitespaces)] = key == nil ? "true" : part
            }
            part = ""
            key = nil
        }
        var characters = text.makeIterator()
        while let character = characters.next() {
            switch character {
            case "\\": if let next = characters.next() { part.append(next) }
            case ";": finish()
            case "=" where key == nil:
                key = part
                part = ""
            default: part.append(character)
            }
        }
        finish()
        return result
    }
}

enum Hysteria {
    // Hysteria 1 needs both sides' bandwidth. These are the values of its own client template.
    static let defaultUp = "10"
    static let defaultDown = "50"

    static func obfs(_ node: ProxyNode, _ type: String?, _ password: String?) throws {
        // Some panels only send the password; there was a single disguise for years.
        let name: String
        if let type {
            if TLSSettings.isOff(type) { return }
            name = type.lowercased()
        } else {
            guard password != nil else { return }
            name = "salamander"
        }
        node.set("obfs", name)
        try node.require("obfs-password", password, "%@ 缺少密码", node.name)
    }
}

enum WireGuard {
    private static let missing = "WireGuard URI 需要私钥与地址字段，当前请导入 Clash YAML"

    struct Peer {
        var server: String?
        var port: Int?
        var publicKey: String?
        var presharedKey: String? = nil
        var reserved: [Int] = []
        var allowed: [String] = []
        var keepAlive: Int? = nil
    }

    struct Settings {
        var privateKey: String
        var addresses: [String]
        var peers: [Peer]
        var mtu: Int? = nil
        var dns: [String] = []
        /// AmneziaWG's disguise, already in the core's spelling.
        var amnezia = Fields()
    }

    static func node(_ name: String, _ settings: Settings) throws -> ProxyNode {
        let node = ProxyNode(name, .wireguard)
        let first = settings.peers.first
        try node.endpoint(first?.server, first?.port)
        try node.require("private-key", settings.privateKey, missing)
        let address = settings.addresses.map { unbracketed($0) }
        let ipv4 = address.first { !$0.contains(":") }
        let ipv6 = address.first { $0.contains(":") }
        if ipv4 == nil && ipv6 == nil { throw node.reject(.incomplete, missing) }
        node.set("ip", ipv4)
        node.set("ipv6", ipv6)
        node.set("mtu", settings.mtu)
        node.set("persistent-keepalive", settings.peers.lazy.compactMap(\.keepAlive).first)
        if settings.peers.count == 1, let first {
            for (key, value) in try peer(node, first).pairs where key != "server" && key != "port" { node.set(key, value) }
        } else {
            node.remove("server")
            node.remove("port")
            node.set("peers", .list(try settings.peers.map { item in
                var row = try peer(node, item)
                if item.allowed.isEmpty { row["allowed-ips"] = .list(["0.0.0.0/0", "::/0"]) }
                return .map(row)
            }))
        }
        // Resolvers inside the tunnel only matter when names are resolved there.
        let resolvers = settings.dns.filter { entry in
            entry.allSatisfy { $0.isLetter || $0.isNumber || $0 == "." || $0 == ":" } && entry.contains { $0 == "." || $0 == ":" }
        }
        if !resolvers.isEmpty {
            node.set("remote-dns-resolve", .bool(true))
            node.set("dns", NodeValue(resolvers))
        }
        node.set("amnezia-wg-option", .map(settings.amnezia))
        return node
    }

    private static func unbracketed(_ value: String) -> String {
        var text = value.trimmingCharacters(in: .whitespaces)
        if text.hasPrefix("["), text.hasSuffix("]") { text = String(text.dropFirst().dropLast()) }
        return text
    }

    private static func peer(_ node: ProxyNode, _ peer: Peer) throws -> Fields {
        let host = unbracketed(peer.server ?? "").trimmingCharacters(in: .whitespaces)
        guard !host.isEmpty, let port = peer.port, (1...65535).contains(port),
              let key = peer.publicKey, !key.trimmingCharacters(in: .whitespaces).isEmpty else {
            throw node.reject(.incomplete, missing)
        }
        return [
            "server": .string(host), "port": .int(port), "public-key": .string(key),
            "pre-shared-key": NodeValue(peer.presharedKey), "reserved": NodeValue(peer.reserved),
            "allowed-ips": NodeValue(peer.allowed),
        ]
    }

    /// Cloudflare WARP's client id: `1,2,3`, `[1,2,3]` or Base64 of the three bytes.
    static func reserved(_ value: NodeValue?) -> [Int] {
        var numbers: [Int?] = []
        switch value {
        case let .list(items):
            numbers = items.map { item in
                switch item {
                case let .int(number): number
                case let .double(number): number == number.rounded() && abs(number) < 1e9 ? Int(number) : nil
                case let .string(text): Int(text.trimmingCharacters(in: .whitespaces))
                default: nil
                }
            }
        case let .string(text):
            var body = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if body.hasPrefix("["), body.hasSuffix("]") { body = String(body.dropFirst().dropLast()) }
            if body.contains(",") {
                numbers = body.split(separator: ",", omittingEmptySubsequences: false).map { Int($0.trimmingCharacters(in: .whitespaces)) }
            } else {
                numbers = Data(base64Encoded: body).map { $0.map { Int($0) } } ?? []
            }
        default: break
        }
        let valid = numbers.compactMap { $0 }.filter { (0...255).contains($0) }
        return numbers.count == 3 && valid.count == 3 ? valid : []
    }

    private static let amneziaNumbers = ["jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "itime"]
    private static let amneziaTexts = ["h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5", "j1", "j2", "j3"]

    /// `values` has lower-case keys.
    static func amnezia(_ values: Fields) -> Fields {
        var result = Fields()
        for key in amneziaNumbers { if let number = values.int(key) { result[key] = .int(number) } }
        for key in amneziaTexts { if let text = values.text(key) { result[key] = .string(text) } }
        return result
    }
}
