import Foundation

/// Text (one entry per line) or YAML (`payload:`) rule lists, validated entry by entry as on Android.
/// Anything that cannot be validated refuses the whole list instead of reaching the core.
public enum RuleSets {
    public enum Behavior: String, Codable, CaseIterable, Sendable { case domain, ipcidr, classical }

    public static let maxEntries = 100_000
    public static let maxTotalEntries = 200_000
    public static let maxSets = 32
    static let classicalTypes: Set<String> = [
        "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "IP-CIDR", "IP-CIDR6", "DST-PORT",
        "PROCESS-NAME", "GEOSITE", "GEOIP", "IP-ASN",
    ]

    public static func parse(_ body: String, behavior: Behavior) throws -> [String] {
        var text = Substring(body)
        if text.hasPrefix("\u{FEFF}") { text = text.dropFirst() }
        let lines = text.split(whereSeparator: \.isNewline)
        let payload = lines.firstIndex { $0.trimmingCharacters(in: .whitespaces).hasPrefix("payload:") }
        var entries: [String] = []
        var seen = Set<String>()
        for (index, raw) in lines.enumerated() {
            var line = raw.trimmingCharacters(in: .whitespaces)
            if let payload {
                if index == payload {
                    guard line == "payload:" else { throw ImportFailure("规则集 YAML 格式无效") }
                }
                if index <= payload || line.isEmpty || line.hasPrefix("#") { continue }
                guard line.hasPrefix("- ") else { break }
                line = String(line.dropFirst(2)).trimmingCharacters(in: .whitespaces)
                if let comment = line.range(of: " #") { line = String(line[..<comment.lowerBound]).trimmingCharacters(in: .whitespaces) }
            }
            line = line.trimmingCharacters(in: CharacterSet(charactersIn: "'\""))
            if line.isEmpty || line.hasPrefix("#") || line.hasPrefix("//") { continue }
            let entry = try normalize(line, behavior: behavior)
            if seen.insert(entry).inserted { entries.append(entry) }
            guard entries.count <= maxEntries else { throw ImportFailure("规则集条目超过上限") }
        }
        guard !entries.isEmpty else { throw ImportFailure("规则集没有有效条目") }
        return entries
    }

    public static func normalize(_ entry: String, behavior: Behavior) throws -> String {
        let invalid = ImportFailure("规则集包含无法校验的条目，已拒绝导入")
        guard entry.utf8.count <= 300, entry.utf8.allSatisfy({ (32...126).contains($0) }) else { throw invalid }
        switch behavior {
        case .domain:
            guard validDomain(entry, prefixes: true) else { throw invalid }
            return entry.lowercased()
        case .ipcidr:
            guard validCIDR(entry) else { throw invalid }
            return entry
        case .classical:
            let parts = entry.split(separator: ",", omittingEmptySubsequences: false).map { $0.trimmingCharacters(in: .whitespaces) }
            guard parts.count == 2 || parts.count == 3 else { throw invalid }
            let type = parts[0].uppercased(), value = parts[1]
            guard classicalTypes.contains(type),
                  parts.count == 2 || parts[2] == "no-resolve" && ["IP-CIDR", "IP-CIDR6", "GEOIP", "IP-ASN"].contains(type) else { throw invalid }
            let valid = switch type {
            case "DOMAIN", "DOMAIN-SUFFIX": validDomain(value, prefixes: false)
            case "IP-CIDR": validCIDR(value) && !value.contains(":")
            case "IP-CIDR6": validCIDR(value) && value.contains(":")
            case "DST-PORT": validPorts(value)
            case "IP-ASN": value.count <= 10 && UInt32(value) != nil
            default: validToken(value)
            }
            guard valid else { throw invalid }
            return ([type, value] + parts.dropFirst(2)).joined(separator: ",")
        }
    }

    /// Letters, digits, `-` and `_` in dot separated labels; `+.`, `*.` or `.` may lead a list entry.
    public static func validDomain(_ value: String, prefixes: Bool) -> Bool {
        var name = Substring(value)
        if prefixes {
            if name.hasPrefix("+.") || name.hasPrefix("*.") { name = name.dropFirst(2) }
            else if name.hasPrefix(".") { name = name.dropFirst() }
        }
        guard !name.isEmpty, name.utf8.count <= 253 else { return false }
        return name.split(separator: ".", omittingEmptySubsequences: false).allSatisfy { label in
            (1...63).contains(label.utf8.count) && label.first != "-" && label.last != "-" &&
            label.utf8.allSatisfy { isWord($0) || $0 == UInt8(ascii: "-") }
        }
    }

    public static func validCIDR(_ value: String) -> Bool {
        let parts = value.split(separator: "/", omittingEmptySubsequences: false)
        guard parts.count == 2, let length = Int(parts[1]), String(length) == parts[1], length >= 0 else { return false }
        let address = String(parts[0])
        if address.contains(":") {
            return length <= 128 && address.utf8.count <= 45 &&
                address.utf8.allSatisfy { isHex($0) || $0 == UInt8(ascii: ":") || $0 == UInt8(ascii: ".") }
        }
        let octets = address.split(separator: ".", omittingEmptySubsequences: false)
        return length <= 32 && octets.count == 4 && octets.allSatisfy { UInt8($0) != nil && (($0.count == 1) || $0.first != "0") }
    }

    /// One port or a range such as `8000-9000`.
    public static func validPorts(_ value: String) -> Bool {
        let parts = value.split(separator: "-", omittingEmptySubsequences: false)
        let numbers = parts.map { $0.count <= 5 && $0.utf8.allSatisfy { (48...57).contains($0) } ? Int($0) : nil }
        guard (1...2).contains(parts.count), numbers.allSatisfy({ $0.map { $0 <= 65_535 } == true }) else { return false }
        return parts.count == 1 || numbers[0]! <= numbers[1]!
    }

    /// Category and process names such as `category-ads-all` or `geolocation-!cn`.
    public static func validToken(_ value: String) -> Bool {
        (1...128).contains(value.utf8.count) && value.utf8.allSatisfy { isWord($0) || ".@!+-".utf8.contains($0) }
    }

    private static func isWord(_ byte: UInt8) -> Bool {
        (48...57).contains(byte) || (65...90).contains(byte) || (97...122).contains(byte) || byte == UInt8(ascii: "_")
    }
    private static func isHex(_ byte: UInt8) -> Bool {
        (48...57).contains(byte) || (65...70).contains(byte) || (97...102).contains(byte)
    }
}
