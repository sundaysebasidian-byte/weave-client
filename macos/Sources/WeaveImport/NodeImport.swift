import Foundation

/// Recognizes a subscription's format and converts it into the core's own node list.
/// Clash YAML is not handled here: the caller reads it with its YAML parser first.
public enum NodeImport {
    public enum Format: String, Sendable { case wireGuard, openVPN, singBox, xray, sip008, links }

    public struct Result: Sendable {
        public let format: Format
        public let converted: ConvertedNodes
        public var skipped: [SkippedNode] { converted.skipped }
        /// A Clash provider document holding every usable node.
        public var payload: String {
            "proxies:\n" + converted.nodes.map { "  - " + NodeValue.map($0).json }.joined(separator: "\n") + "\n"
        }
    }

    /// Nil when the text is none of these formats, such as a Clash configuration.
    public static func read(_ text: String) throws -> Result? {
        let text = clean(text)
        guard !text.isEmpty else { return nil }
        var json: NodeValue?
        if text.hasPrefix("{") || text.hasPrefix("[") || text.hasPrefix("//") || text.hasPrefix("/*") {
            // A broken document falls through, so a Clash file starting like this is still tried.
            json = try? RelaxedJSON.document(text)
        }
        let objects: [Fields] = switch json {
        case let .map(fields): [fields]
        case let .list(items): items.compactMap(\.fields)
        default: []
        }
        var found: (Format, ConvertedNodes)?
        if WireGuardConfReader.matches(text) {
            found = (.wireGuard, try WireGuardConfReader.read(text))
        } else if OpenVPNReader.matches(text) {
            found = (.openVPN, try OpenVPNReader.read(text))
        } else if let root = objects.first(where: SingBoxReader.matches) {
            found = (.singBox, try SingBoxReader.read(root))
        } else if !objects.filter(XrayReader.matches).isEmpty {
            found = (.xray, try XrayReader.read(objects.filter(XrayReader.matches)))
        } else if let json, let servers = SIP008Reader.servers(json) {
            found = (.sip008, try SIP008Reader.read(servers))
        } else if ShareLinkReader.looksLikeList(text) {
            found = (.links, try ShareLinkReader.read(text))
        }
        guard let (format, converted) = found else { return nil }
        return Result(format: format, converted: converted.withUniqueNames())
    }

    public static func clean(_ text: String) -> String {
        var result = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if result.hasPrefix("\u{FEFF}") { result.removeFirst() }
        return String(result.drop(while: \.isWhitespace))
    }

    /// The text inside a Base64 envelope, or nil when the whole text is not one.
    public static func unwrap(_ text: String) -> String? {
        let compact = String(clean(text).unicodeScalars.filter { !CharacterSet.whitespacesAndNewlines.contains($0) })
        guard compact.utf8.count > 16 else { return nil }
        return decodeEnvelope(compact).map(clean)
    }

    public static func isWebPage(_ text: String) -> Bool {
        let text = clean(text)
        guard text.hasPrefix("<") else { return false }
        let start = text.prefix(512).lowercased()
        return start.hasPrefix("<!doctype html") || start.contains("<html")
    }
}
