import Foundation

/// The address behind whatever a person pastes or scans: a plain link, or another client's
/// `clash://install-config?url=…` wrapper. Mirrors Android's ExternalImportParser.
public struct SubscriptionLink: Equatable, Sendable {
    public let url: String
    /// From the link's label or its `name` parameter.
    public let name: String?

    private static let wrappers: Set<String> = [
        "clash", "clashmeta", "clash-verge", "clashmi", "flclash", "karing", "sing-box", "hiddify", "weave", "mihomo",
    ]
    private static let foreign: Set<String> = ["sub", "v2rayng", "v2raytun", "shadowrocket", "stash", "surge", "happ", "sn"]

    public static func parse(_ text: String) -> SubscriptionLink? { parse(text, depth: 0) }

    private static func parse(_ text: String, depth: Int) -> SubscriptionLink? {
        let value = NodeImport.clean(text)
        guard depth <= 4, !value.contains(where: \.isNewline), let link = ShareLink(value) else { return nil }
        let label = link.label.isEmpty ? nil : link.label
        switch link.scheme {
        case "https":
            return remote(value, name: nil)
        case "http":
            // Nodes are written `http://user:password@host:port`; an address with a path is a
            // subscription, and the same server nearly always offers it over HTTPS.
            guard link.userInfo == nil, link.portText == nil, isDocument(link.body) else { return nil }
            return remote("https" + value.dropFirst(4), name: nil)
        case let scheme where wrappers.contains(scheme):
            if scheme == "weave", link.host.lowercased() == "lan" { return nil }
            let path = scheme == "hiddify" || scheme == "weave" ? importPath(link.body) : ""
            // In a literal path the query belongs to the address, even with keys like `url`.
            if path.lowercased().hasPrefix("https://") { return remote(path, name: label) }
            if !path.isEmpty, !path.hasPrefix("?") {
                return remote(percentDecode(String(path.prefix { $0 != "?" })), name: link.query.text("name") ?? label)
            }
            return parameter(link, label: label)
        case let scheme where foreign.contains(scheme):
            if let inner = value.dropFirst(scheme.count + 3).range(of: #"(?<=^|/)(?:https|sub)://.+$"#, options: [.regularExpression, .caseInsensitive]) {
                return parse(String(value[inner]), depth: depth + 1)
            }
            if let found = parameter(link, label: label) { return found }
            guard scheme == "sub", let source = decodeEnvelope(String(link.body.prefix { $0 != "?" })) else { return nil }
            return remote(NodeImport.clean(source), name: link.query.text("remarks", "remark") ?? label)
        default:
            return nil
        }
    }

    /// `?url=`. Many sites forget to encode the address, so its own parameters look like the link's.
    private static func parameter(_ link: ShareLink, label: String?) -> SubscriptionLink? {
        if let range = link.rawQuery.range(of: #"(?<=^|&)url=https://[^?]+\?.+$"#, options: [.regularExpression, .caseInsensitive]) {
            let source = String(link.rawQuery[range].dropFirst(4))
            if let mark = source.range(of: "&name=", options: .backwards), !source[mark.upperBound...].isEmpty,
               !source[mark.upperBound...].contains("&") {
                return remote(String(source[..<mark.lowerBound]), name: percentDecode(String(source[mark.upperBound...]), form: true))
            }
            return remote(source, name: label)
        }
        guard let source = link.query.text("url") else { return nil }
        return remote(source, name: link.query.text("name", "remarks", "remark") ?? label)
    }

    private static func importPath(_ body: String) -> String {
        guard body.lowercased().hasPrefix("import/") else { return "" }
        return String(body.dropFirst(7))
    }

    private static func isDocument(_ body: String) -> Bool {
        guard let start = body.firstIndex(where: { $0 == "/" || $0 == "?" }) else { return false }
        return body[start...].count > 1
    }

    private static func remote(_ address: String, name: String?) -> SubscriptionLink? {
        let value = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let link = ShareLink(value), link.scheme == "https", !link.host.isEmpty else { return nil }
        // A label after # is for people and is never sent.
        return SubscriptionLink(url: escaped(String(value.prefix { $0 != "#" })), name: clean(name) ?? clean(link.label))
    }

    /// Escapes the characters pasted addresses often contain raw, such as a converter's `|`, and
    /// non-ASCII text; everything else stays byte for byte, as signed addresses depend on it.
    public static func escaped(_ value: String) -> String {
        var result = ""
        for byte in value.utf8 {
            if byte <= 0x20 || byte >= 0x7F || "\"<>\\^`{|}".utf8.contains(byte) {
                result += String(format: "%%%02X", Int(byte))
            } else {
                result.unicodeScalars.append(UnicodeScalar(byte))
            }
        }
        return result
    }

    private static func clean(_ name: String?) -> String? {
        guard let name else { return nil }
        let kept = name.unicodeScalars.filter {
            !CharacterSet.controlCharacters.subtracting(CharacterSet(charactersIn: "\u{200C}\u{200D}")).contains($0)
        }
        let text = String(String.UnicodeScalarView(kept)).trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? nil : String(text.prefix(80))
    }

    /// Walless answers with a collapsed node list unless asked not to. Only its own hosts are
    /// touched, and a query that already chooses is kept.
    public static func adapted(_ url: String) -> String {
        guard let link = ShareLink(url) else { return url }
        var host = link.host.lowercased()
        while host.hasSuffix(".") { host.removeLast() }
        let roots = ["wallesspku.space", "wallesspku.org", "wallesspku.com", "wallesspku.net", "walless.top", "941321.xyz"]
        guard roots.contains(where: { host == $0 || host.hasSuffix("." + $0) }) else { return url }
        let base = url.prefix { $0 != "?" && $0 != "#" }
        let parts = link.rawQuery.isEmpty ? [] : link.rawQuery.components(separatedBy: "&")
        let legacy = parts.contains("client=cfa") && parts.contains("provider=false")
            && (parts.count == 2 || parts.count == 3 && parts.contains("cluster=false"))
        if !legacy, parts.contains(where: { $0.prefix { $0 != "=" }.lowercased() == "cluster" }) { return url }
        return base + "?" + (legacy || parts.isEmpty ? "cluster=false" : link.rawQuery + "&cluster=false")
    }
}
