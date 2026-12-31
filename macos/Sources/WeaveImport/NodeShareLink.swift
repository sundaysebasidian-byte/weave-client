import Foundation

/// Android's node sharing: a link is offered only when reading it back gives the same node,
/// so nothing is silently lost or added.
public enum NodeShareLink {
    public static func export(_ node: Fields) -> String? {
        var node = node
        // A port written as text means the same.
        if let text = node["port"]?.string, let port = Int(text) { node["port"] = .int(port) }
        guard let link = candidate(node), link.utf8.count <= 32 * 1024,
              let back = try? NodeImport.read(link), back.converted.nodes.count == 1,
              normalized(back.converted.nodes[0]) == normalized(node) else { return nil }
        return link
    }

    private static func normalized(_ node: Fields) -> Fields {
        var result = node
        if result["network"] == "tcp" { result["network"] = nil }
        if result["tls"] == false { result["tls"] = nil }
        if result["udp"] == false { result["udp"] = nil }
        if result["type"] == "vmess" {
            if result["alterId"] == nil { result["alterId"] = 0 }
            if result["cipher"] == nil { result["cipher"] = "auto" }
        }
        return result
    }

    private static func escape(_ value: String) -> String {
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789.-*_")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? ""
    }

    private static func candidate(_ node: Fields) -> String? {
        guard let type = node["type"]?.string, let protocolType = CoreProtocol(rawValue: type),
              let name = node["name"]?.string, let server = node["server"]?.string, case let .int(port)? = node["port"],
              !server.trimmingCharacters(in: .whitespaces).isEmpty,
              !server.unicodeScalars.contains(where: { "/?#@[]% ".unicodeScalars.contains($0) || CharacterSet.controlCharacters.contains($0) }) else {
            return nil
        }
        let password = node["password"]?.string
        let login: String
        switch protocolType {
        case .shadowsocks:
            guard let password, let cipher = node["cipher"]?.string else { return nil }
            login = Data("\(cipher):\(password)".utf8).base64EncodedString()
                .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
                .replacingOccurrences(of: "=", with: "")
        case .vless, .vmess:
            guard let uuid = node["uuid"]?.string else { return nil }
            login = escape(uuid)
        case .trojan, .hysteria2, .anytls:
            guard let password else { return nil }
            login = escape(password)
        case .socks5:
            if let password {
                guard let user = node["username"]?.string else { return nil }
                login = escape(user) + ":" + escape(password)
            } else {
                login = ""
            }
        default:
            return nil
        }
        let ws = node["ws-opts"]?.fields
        let reality = node["reality-opts"]?.fields
        var parameters: [(String, NodeValue?)] = [
            ("type", node["network"]), ("path", ws?["path"]), ("host", ws?["headers"]?.fields?["Host"]),
            ("serviceName", node["grpc-opts"]?.fields?["grpc-service-name"]),
            ("sni", node["sni"] ?? node["servername"]), ("fp", node["client-fingerprint"]),
            ("pbk", reality?["public-key"]), ("sid", reality?["short-id"]),
            ("alpn", node["alpn"]?.items.map { .string($0.compactMap(\.text).joined(separator: ",")) }),
            ("flow", node["flow"]), ("packetEncoding", node["packet-encoding"]), ("pcs", node["fingerprint"]),
            ("encryption", protocolType == .vmess ? node["cipher"] : node["encryption"]),
            ("obfs", node["obfs"]), ("obfs-password", node["obfs-password"]), ("mport", node["ports"]),
        ]
        if node["tls"] == true { parameters.append(("security", reality != nil ? "reality" : "tls")) }
        if node["skip-cert-verify"] == true { parameters.append(("insecure", "1")) }
        if protocolType.udpSwitch, node["udp"] != true { parameters.append(("udp", "0")) }
        let query = parameters.compactMap { key, value -> String? in
            guard let value else { return nil }
            // An empty string is a value too; `text` would drop it.
            guard let text = value.string ?? value.text else { return nil }
            return "\(key)=\(escape(text))"
        }.joined(separator: "&")
        let host = server.contains(":") ? "[\(server)]" : server
        let authority = login.isEmpty ? host : "\(login)@\(host)"
        return "\(protocolType.type)://\(authority):\(port)\(query.isEmpty ? "" : "?\(query)")#\(escape(name))"
    }
}
