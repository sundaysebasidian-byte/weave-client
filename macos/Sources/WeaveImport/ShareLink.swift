import Foundation

/// `scheme://user@host:port/path?query#label`, read the way clients write it. URL parsers refuse
/// raw spaces, braces, underscores in host names and Hysteria port ranges, all of which occur in
/// working subscriptions, so the parts are separated here instead.
struct ShareLink {
    let scheme: String
    /// Everything between `://` and the label.
    let body: String
    /// Still percent-encoded: only a literal colon separates user from password.
    let userInfo: String?
    let host: String
    let portText: String?
    let rawQuery: String
    let label: String
    /// Keys are lower case, since generators disagree about `serviceName` or `allowInsecure`.
    let query: Fields

    var port: Int? { portText.flatMap { Int($0) }.flatMap { (1...65535).contains($0) ? $0 : nil } }
    var name: String { label.contains(where: { !$0.isWhitespace }) ? label : "\(scheme) 节点" }
    var user: String { percentDecode(userInfo ?? "") }

    /// User and password; a single Base64 value holding both is also common.
    func login() -> (String, String?) {
        let raw = userInfo ?? ""
        if !raw.contains(":") {
            if let decoded = decodeBase64Text(raw), decoded.contains(":"),
               !decoded.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) {
                let parts = decoded.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
                return (String(parts[0]), String(parts[1]))
            }
            return (percentDecode(raw), nil)
        }
        let parts = raw.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
        return (percentDecode(String(parts[0])), percentDecode(String(parts[1])))
    }

    static func scheme(of line: some StringProtocol) -> String? {
        guard let range = line.range(of: "://") else { return nil }
        let scheme = line[line.startIndex..<range.lowerBound]
        guard (1...32).contains(scheme.utf8.count), scheme.first?.isASCII == true, scheme.first?.isLetter == true,
              scheme.utf8.allSatisfy({ (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 43 || $0 == 46 || $0 == 45 }) else { return nil }
        return scheme.lowercased()
    }

    init?(_ line: String) {
        guard let scheme = Self.scheme(of: line), let range = line.range(of: "://") else { return nil }
        self.scheme = scheme
        let rest = line[range.upperBound...]
        let hash = rest.firstIndex(of: "#")
        let body = String(hash.map { rest[..<$0] } ?? rest)
        self.body = body
        label = hash.map { percentDecode(String(rest[rest.index(after: $0)...])) } ?? ""
        let beforeQuery = body.prefix { $0 != "?" }
        // Unescaped Base64 user names may contain a slash, and paths may contain an @.
        let slash = beforeQuery.firstIndex(of: "/")
        var at = slash.map { beforeQuery[...$0].lastIndex(of: "@") } ?? beforeQuery.lastIndex(of: "@")
        if at == nil { at = beforeQuery.lastIndex(of: "@") }
        let address = at.map { beforeQuery[beforeQuery.index(after: $0)...] } ?? beforeQuery
        userInfo = at.map { String(beforeQuery[..<$0]) }
        (host, portText) = Self.splitAuthority(String(address.prefix { $0 != "/" }))
        let raw = body.firstIndex(of: "?").map { String(body[body.index(after: $0)...]) } ?? ""
        rawQuery = raw
        query = readQuery(raw, key: {
            var key = percentDecode($0, form: true)
            // Links copied from a web page can still contain HTML entities.
            if key.hasPrefix("amp;") { key.removeFirst(4) }
            return key.lowercased()
        }, value: { percentDecode($0, form: true) })
    }

    static func splitAuthority(_ authority: String) -> (String, String?) {
        if authority.hasPrefix("[") {
            guard let end = authority.firstIndex(of: "]") else { return ("", nil) }
            let suffix = authority[authority.index(after: end)...]
            // A bracketed host may have no port, or a colon-delimited port or range.
            // Discarding another suffix would silently substitute the default port.
            guard suffix.isEmpty || suffix.hasPrefix(":") else { return ("", nil) }
            return (String(authority[authority.index(after: authority.startIndex)..<end]),
                    suffix.isEmpty ? nil : String(suffix.dropFirst()))
        }
        guard let colon = authority.lastIndex(of: ":") else { return (percentDecode(authority), nil) }
        return (percentDecode(String(authority[..<colon])), String(authority[authority.index(after: colon)...]))
    }
}
