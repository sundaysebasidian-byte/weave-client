import Foundation

/// The `wg-quick` file every WireGuard provider offers, with the AmneziaWG additions.
enum WireGuardConfReader {
    private static func hasSection(_ text: String, _ name: String) -> Bool {
        text.split(whereSeparator: \.isNewline).contains {
            $0.trimmingCharacters(in: .whitespaces).lowercased() == "[\(name)]"
        }
    }

    static func matches(_ text: String) -> Bool { hasSection(text, "interface") && hasSection(text, "peer") }

    static func read(_ text: String) throws -> ConvertedNodes {
        var label: String?
        var sections: [(local: Bool, values: Fields)] = []
        for raw in text.split(whereSeparator: \.isNewline) {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("#") || line.hasPrefix(";") {
                let comment = String(line.dropFirst()).trimmingCharacters(in: .whitespaces)
                if label == nil && !comment.isEmpty {
                    label = (comment.range(of: "Name =").map { String(comment[$0.upperBound...]) } ?? comment).trimmingCharacters(in: .whitespaces)
                }
                continue
            }
            if line.hasPrefix("[") {
                sections.append((line.lowercased() == "[interface]", Fields()))
                continue
            }
            guard let equals = line.firstIndex(of: "="), equals != line.startIndex, !sections.isEmpty else { continue }
            let key = line[..<equals].trimmingCharacters(in: .whitespaces).lowercased()
            var value = String(line[line.index(after: equals)...])
            if let comment = value.range(of: " #") { value = String(value[..<comment.lowerBound]) }
            value = value.trimmingCharacters(in: .whitespaces)
            // Address, DNS and AllowedIPs may be repeated instead of listed.
            let last = sections.count - 1
            sections[last].values[key] = .string(sections[last].values[key]?.string.map { "\($0),\(value)" } ?? value)
        }
        let local = sections.first { $0.local }?.values ?? Fields()
        let peers = sections.filter { !$0.local }.map { section -> WireGuard.Peer in
            let peer = section.values
            let (host, port) = ShareLink.splitAuthority(peer.text("endpoint") ?? "")
            return WireGuard.Peer(server: host, port: port.flatMap { Int($0) }, publicKey: peer.text("publickey"),
                                  presharedKey: peer.text("presharedkey"),
                                  reserved: WireGuard.reserved(peer["reserved"] ?? local["reserved"]),
                                  allowed: peer.strings("allowedips"), keepAlive: peer.int("persistentkeepalive"))
        }
        let name = label.flatMap { $0.count <= 60 ? $0 : nil } ?? "WireGuard"
        var collector = NodeCollector()
        try collector.collect(name) {
            [try WireGuard.node(name, WireGuard.Settings(
                privateKey: local.text("privatekey") ?? "", addresses: local.strings("address"), peers: peers,
                mtu: local.int("mtu"), dns: local.strings("dns"), amnezia: WireGuard.amnezia(local)))]
        }
        return try collector.finish("未识别到受支持的节点或配置")
    }
}

/// An OpenVPN client profile (`.ovpn`) with its certificates inside. The core supports a subset of
/// OpenVPN. Everything that would change how the connection is made and that the core lacks is
/// refused, because ignoring it only fails later without a reason.
public enum OpenVPNReader {
    private static let ciphers: Set<String> = [
        "AES-128-GCM", "AES-192-GCM", "AES-256-GCM", "AES-128-CBC", "AES-192-CBC", "AES-256-CBC", "CHACHA20-POLY1305",
    ]
    /// What an OpenVPN client offers when its profile names no ciphers.
    private static let defaultCiphers = ["AES-256-GCM", "AES-128-GCM", "CHACHA20-POLY1305"]
    private static let digests: Set<String> = ["MD5", "SHA1", "SHA256", "SHA384", "SHA512"]
    private static let fileKeys = ["ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "pkcs12"]
    /// Obfuscation patches, outer proxies and static keys that the core cannot reproduce.
    private static let unsupportedKeys = ["scramble", "http-proxy", "socks-proxy", "secret", "pkcs11-id", "fragment"]
    private static let credentials = "auth-user-pass"
    /// Followed by the option as the profile spells it.
    private static let unsupportedOption = "随包内核不支持这份 OpenVPN 配置里的选项 · %@"

    private struct Remote {
        let host: String
        let portText: String?
        let proto: String?
        var identity: String { "\(host)\u{0}\(portText.map { Int($0).map(String.init) ?? $0 } ?? "-")\u{0}\(proto ?? "-")" }
    }

    public static func matches(_ text: String) -> Bool {
        var remote = false, marker = false
        for raw in text.split(whereSeparator: \.isNewline) {
            let line = raw.trimmingCharacters(in: .whitespaces)
            let words = line.split(whereSeparator: \.isWhitespace).map(String.init)
            guard let first = words.first else { continue }
            if first == "remote" && words.count > 1 { remote = true }
            let rest = words.dropFirst()
            if (first == "client" || first == "tls-client" || first == "<ca>") && (rest.first.map { $0.hasPrefix("#") || $0.hasPrefix(";") } ?? true) { marker = true }
            if (first == "dev" || first == "dev-type"), let device = rest.first, device.hasPrefix("tun") || device.hasPrefix("tap") { marker = true }
        }
        return remote && marker
    }

    /// Puts the typed account into the profile, in the form that OpenVPN itself defines for it.
    public static func withAccount(_ text: String, user: String, password: String) throws -> String {
        guard matches(text) else { return text }
        guard !user.trimmingCharacters(in: .whitespaces).isEmpty,
              !(user + password).unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) else {
            throw ImportFailure("用户名或密码无效")
        }
        var trimmed = text
        while trimmed.last?.isWhitespace == true { trimmed.removeLast() }
        return trimmed + "\n<\(credentials)>\n\(user)\n\(password)\n</\(credentials)>\n"
    }

    static func read(_ text: String) throws -> ConvertedNodes {
        var options: [String: [String]] = [:]
        var blocks: [String: String] = [:]
        var remotes: [Remote] = []
        var label: String?
        var defaultRemotePort: String?
        let lines = text.split(separator: "\n", omittingEmptySubsequences: false).map {
            String($0.hasSuffix("\r") ? $0.dropLast() : $0)
        }
        var index = 0
        while index < lines.count {
            let line = lines[index].trimmingCharacters(in: .whitespaces)
            index += 1
            if line.hasPrefix("#") || line.hasPrefix(";") {
                if label == nil, let marker = line.range(of: "FRIENDLY_NAME=") {
                    let value = line[marker.upperBound...].trimmingCharacters(in: .whitespaces)
                    if !value.isEmpty { label = value }
                }
                continue
            }
            // A <connection> block only groups the options of one server.
            if line.hasPrefix("<"), line.hasSuffix(">"), line.count > 2 {
                let block = String(line.dropFirst().dropLast())
                if block != "connection", block.allSatisfy({ ($0.isASCII && ($0.isLowercase || $0.isNumber)) || $0 == "-" }) {
                    var content: [String] = []
                    var closed = false
                    while index < lines.count {
                        let inner = lines[index]
                        index += 1
                        if inner.trimmingCharacters(in: .whitespaces) == "</\(block)>" {
                            closed = true
                            break
                        }
                        var trimmed = inner
                        while trimmed.last?.isWhitespace == true { trimmed.removeLast() }
                        content.append(trimmed)
                    }
                    guard closed else { throw NodeRejected(.malformed, "OpenVPN 内嵌配置缺少结束标签").failure }
                    blocks[block] = content.joined(separator: "\n").trimmingCharacters(in: CharacterSet(charactersIn: "\n"))
                    continue
                }
            }
            let words = words(line)
            guard var key = words.first else { continue }
            if key.hasPrefix("--") { key.removeFirst(2) }
            key = key.lowercased()
            let values = Array(words.dropFirst())
            if key == "remote" {
                if let host = values.first {
                    remotes.append(Remote(host: host, portText: values.count > 1 ? values[1] : nil, proto: values.count > 2 ? values[2] : nil))
                }
            } else {
                options[key] = values
                // Both directives update the default remote port. Keep the last spelling and
                // distinguish invalid explicit values from an omitted port.
                if key == "port" || key == "rport" { defaultRemotePort = values.first ?? "" }
            }
        }

        var collector = NodeCollector()
        let name = label.flatMap { $0.count <= 60 ? $0 : nil } ?? "OpenVPN"
        var seen = Set<String>()
        let distinct = remotes.filter { seen.insert($0.identity).inserted }
        for (position, remote) in distinct.enumerated() {
            let title = distinct.count == 1 ? name : "\(name) \(position + 1)"
            try collector.collect(title) { [try node(title, remote, defaultRemotePort, options, blocks)] }
        }
        return try collector.finish("未识别到受支持的节点或配置")
    }

    private static func node(_ name: String, _ remote: Remote, _ defaultRemotePort: String?,
                             _ options: [String: [String]], _ blocks: [String: String]) throws -> ProxyNode {
        let node = ProxyNode(name, .openvpn)
        func first(_ key: String) -> String? { options[key]?.first }
        func unsupported(_ what: String) -> NodeRejected { node.reject(.option, unsupportedOption, what) }

        if let found = unsupportedKeys.first(where: { options[$0] != nil || blocks[$0] != nil }) { throw unsupported(found) }
        if (first("dev-type") ?? first("dev"))?.hasPrefix("tap") == true { throw unsupported("dev tap") }
        let selected = remote.portText ?? defaultRemotePort
        try node.endpoint(remote.host, selected.map { Int($0) } ?? 1194)
        let proto = (remote.proto ?? first("proto") ?? "udp").lowercased()
        if proto.hasPrefix("udp") { node.set("proto", "udp") }
        else if proto.hasPrefix("tcp") { node.set("proto", "tcp") }
        else { throw unsupported("proto \(proto)") }

        let missing = fileKeys.first { key in blocks[key] == nil && (options[key]?.first.map { $0 != "[inline]" } ?? false) }
        if missing != nil { throw node.reject(.incomplete, "OpenVPN 配置引用了外部文件，请导入证书已内嵌的配置") }
        if blocks["pkcs12"] != nil { throw unsupported("pkcs12") }
        try node.require("ca", pem(blocks["ca"]), "OpenVPN 配置缺少 CA 证书")
        node.set("cert", pem(blocks["cert"]))
        node.set("key", pem(blocks["key"]))
        for key in ["tls-auth", "tls-crypt", "tls-crypt-v2"] { node.set(key, blocks[key]) }
        if blocks["tls-auth"] != nil {
            let direction = options["tls-auth"].flatMap { $0.count > 1 ? $0[1] : nil }
            node.set("key-direction", first("key-direction") ?? direction)
        }

        if options[credentials] != nil || blocks[credentials] != nil {
            let account = blocks[credentials]?.split(separator: "\n", omittingEmptySubsequences: false).map(String.init) ?? []
            let user = account.first?.trimmingCharacters(in: .whitespaces) ?? ""
            if user.isEmpty { throw OpenVPNAccountNeeded() }
            node.set("username", user)
            node.set("password", account.count > 1 ? account[1] : nil)
        } else if node["cert"] == nil || node["key"] == nil {
            throw node.reject(.incomplete, "OpenVPN 配置缺少客户端证书")
        }

        let cipher = first("cipher")?.uppercased()
        let listed = (first("data-ciphers") ?? first("ncp-ciphers"))?.split(separator: ":").flatMap { item -> [String] in
            if item.uppercased() == "DEFAULT" { return defaultCiphers }
            return [(item.hasPrefix("?") ? String(item.dropFirst()) : String(item)).uppercased()]
        }
        // Modern clients offer the default list even when the profile still names an old cipher.
        var seen = Set<String>()
        let offered = (listed ?? (defaultCiphers + [cipher].compactMap { $0 })).filter { ciphers.contains($0) && seen.insert($0).inserted }
        guard !offered.isEmpty else { throw unsupported("cipher \(cipher ?? listed?.joined(separator: ":") ?? "")") }
        node.set("data-ciphers", NodeValue(offered))
        node.set("cipher", cipher.flatMap { ciphers.contains($0) ? $0 : nil } ?? offered[0])
        node.set("data-ciphers-fallback", first("data-ciphers-fallback")?.uppercased().nilUnless(ciphers.contains))
        // OpenVPN's default differs from the core's.
        let digest = (first("auth") ?? "SHA1").uppercased().replacingOccurrences(of: "SHA-", with: "SHA")
        guard digests.contains(digest) else { throw unsupported("auth \(digest)") }
        node.set("auth", digest)
        let compression = first("compress")?.lowercased()
        if options["compress"] != nil && compression != "lzo" && compression != "migrate" {
            throw unsupported("compress \(compression ?? "")".trimmingCharacters(in: .whitespaces))
        }
        // The core's "yes" only adds the framing that every comp-lzo server expects.
        if options["comp-lzo"] != nil || compression == "lzo" { node.set("comp-lzo", "yes") }

        let keepAlive = options["keepalive"] ?? []
        func positive(_ value: String?) -> Int? { value.flatMap { Int($0) }.flatMap { $0 > 0 ? $0 : nil } }
        node.set("ping", positive(first("ping") ?? keepAlive.first))
        node.set("ping-restart", positive(first("ping-restart") ?? (keepAlive.count > 1 ? keepAlive[1] : nil)))
        node.set("mtu", first("tun-mtu").flatMap { Int($0) }.flatMap { (576...9000).contains($0) ? $0 : nil })
        return node
    }

    /// Certificates usually follow a readable dump that the core does not need.
    private static func pem(_ block: String?) -> String? {
        guard let block else { return nil }
        guard let start = block.range(of: "-----BEGIN ") else { return block }
        return String(block[start.lowerBound...])
    }

    /// Splits one directive, honoring quotes and comments as OpenVPN does.
    private static func words(_ line: String) -> [String] {
        var result: [String] = []
        var word = ""
        var quote: Character?
        var open = false
        var characters = line.makeIterator()
        while let character = characters.next() {
            if character == "\\" && quote != "'" {
                if let next = characters.next() {
                    word.append(next)
                    open = true
                    continue
                }
            }
            if let current = quote {
                if character == current { quote = nil } else { word.append(character) }
            } else if character == "\"" || character == "'" {
                quote = character
                open = true
            } else if character.isWhitespace {
                if open {
                    result.append(word)
                    word = ""
                    open = false
                }
            } else if (character == "#" || character == ";") && !open {
                return result
            } else {
                word.append(character)
                open = true
            }
        }
        if open { result.append(word) }
        return result
    }
}

private extension String {
    func nilUnless(_ test: (String) -> Bool) -> String? { test(self) ? self : nil }
}
