import CryptoKit
import Foundation

/// Android's offline rule module `weave-policy/v1`. The hash and the optional Ed25519 signature
/// cover the same canonical text that Android writes.
public struct PolicyPack: Codable, Equatable, Identifiable, Sendable {
    public enum RuleType: String, Codable, CaseIterable, Sendable {
        case domain, domainSuffix = "domain_suffix", domainKeyword = "domain_keyword"
        case ipCIDR = "ip_cidr", ipCIDR6 = "ip_cidr6", processName = "process_name"
    }

    public enum Action: String, Codable, CaseIterable, Sendable {
        case `default`, direct, reject
    }

    public struct Rule: Codable, Hashable, Sendable {
        public var type: RuleType
        public var value: String
        public var action: Action
    }

    public struct Signature: Codable, Equatable, Sendable {
        public var algorithm: String
        public var publicKey: String
        public var value: String
    }

    public var id: String
    public var name: String
    public var version: Int
    public var description: String
    public var rules: [Rule]
    public var signature: Signature?
    public var active = false

    public static let maxBytes = 512 * 1024
    public static let maxRules = 4096
    private static let format = "weave-policy/v1"

    public var sha256: String { Self.hex(SHA256.hash(data: Data(canonical.utf8))) }

    /// The publisher as the user can compare it, or nil for an unsigned module.
    public var fingerprint: String? {
        signature.flatMap { Data(base64Encoded: $0.publicKey) }.map { Self.hex(SHA256.hash(data: $0)) }
    }

    // MARK: Reading

    public static func decode(_ text: String) throws -> PolicyPack {
        let invalid = ImportFailure("策略包不是有效 JSON")
        guard (1...maxBytes).contains(text.utf8.count) else { throw ImportFailure("策略包必须为 1–512 KiB") }
        var parser = StrictJSON(Array(text.utf8))
        guard case let .map(root) = try? parser.document() else { throw invalid }
        let known: Set<String> = ["format", "id", "name", "version", "description", "rules", "sha256", "signature"]
        guard root.keys.allSatisfy(known.contains), let format = root["format"]?.string,
              let rawID = root["id"]?.string, let rawName = root["name"]?.string, let declared = root["sha256"]?.string,
              case let .int(version)? = root["version"] else { throw invalid }
        guard format == Self.format else { throw ImportFailure("不支持的策略包格式") }
        let id = trimmed(rawID), name = trimmed(rawName)
        guard validID(id) else { throw ImportFailure("策略包 id 无效") }
        guard !name.isEmpty, name.utf16.count <= 120 else { throw ImportFailure("策略包名称无效") }
        guard (1...Int(Int32.max)).contains(version) else { throw ImportFailure("策略包版本无效") }
        var description = ""
        if let value = root["description"] {
            guard let string = value.string else { throw invalid }
            description = trimmed(string)
        }
        guard description.utf16.count <= 1024 else { throw ImportFailure("策略包说明过长") }
        guard let rows = root["rules"]?.items else { throw ImportFailure("策略包缺少 rules") }
        guard (1...maxRules).contains(rows.count) else { throw ImportFailure("策略包规则数量必须为 1–4096") }
        let rules = try rows.enumerated().map { index, row in
            let number = String(index + 1)
            guard let fields = row.fields, Set(fields.keys) == ["type", "action", "value"],
                  let type = fields["type"]?.string, let action = fields["action"]?.string,
                  let raw = fields["value"]?.string else { throw invalid }
            guard let type = RuleType(rawValue: trimmed(type).lowercased()) else { throw ImportFailure("第 %@ 条规则类型不支持", number) }
            guard let action = Action(rawValue: trimmed(action).lowercased()) else { throw ImportFailure("第 %@ 条规则动作不支持", number) }
            let value = trimmed(raw)
            guard valid(type, value) else { throw ImportFailure("第 %@ 条规则值无效", number) }
            return Rule(type: type, value: value, action: action)
        }
        var pack = PolicyPack(id: id, name: name, version: version, description: description, rules: rules)
        let hash = trimmed(declared).lowercased()
        guard hash.utf8.count == 64, hash.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else {
            throw ImportFailure("策略包缺少有效 SHA-256")
        }
        guard hash == pack.sha256 else { throw ImportFailure("策略包 SHA-256 校验失败") }
        if let value = root["signature"] {
            guard let fields = value.fields, Set(fields.keys) == ["algorithm", "publicKey", "value"],
                  let algorithm = fields["algorithm"]?.string, let key = fields["publicKey"]?.string,
                  let signed = fields["value"]?.string else { throw invalid }
            guard algorithm == "Ed25519", verify(key: key, signature: signed, message: Data(pack.canonical.utf8)) else {
                throw ImportFailure("策略包签名校验失败")
            }
            pack.signature = Signature(algorithm: algorithm, publicKey: key, value: signed)
        }
        return pack
    }

    /// A file that `decode` and Android both accept.
    public func encoded() -> String {
        var text = String(canonical.dropLast())
        text += ",\"sha256\":\"\(sha256)\""
        if let signature {
            text += ",\"signature\":{\"algorithm\":\(Self.quote(signature.algorithm)),"
            text += "\"publicKey\":\(Self.quote(signature.publicKey)),\"value\":\(Self.quote(signature.value))}"
        }
        return text + "}"
    }

    /// Key order and escaping are those of Android's `org.json`, which the hash was made from.
    var canonical: String {
        let rows = rules.map {
            "{\"action\":\(Self.quote($0.action.rawValue)),\"type\":\(Self.quote($0.type.rawValue)),\"value\":\(Self.quote($0.value))}"
        }
        return "{\"description\":\(Self.quote(description)),\"format\":\(Self.quote(Self.format)),\"id\":\(Self.quote(id))," +
            "\"name\":\(Self.quote(name)),\"rules\":[\(rows.joined(separator: ","))],\"version\":\(version)}"
    }

    private static func quote(_ value: String) -> String {
        var out = "\""
        for scalar in value.unicodeScalars {
            switch scalar {
            case "\"", "\\", "/":
                out += "\\"
                out.unicodeScalars.append(scalar)
            case "\t": out += "\\t"
            case "\u{8}": out += "\\b"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\u{C}": out += "\\f"
            default:
                if scalar.value < 0x20 {
                    let hex = String(scalar.value, radix: 16)
                    out += "\\u" + String(repeating: "0", count: 4 - hex.count) + hex
                } else {
                    out.unicodeScalars.append(scalar)
                }
            }
        }
        return out + "\""
    }

    /// An RFC 8410 SubjectPublicKeyInfo and an RFC 8032 signature.
    private static func verify(key: String, signature: String, message: Data) -> Bool {
        let prefix: [UInt8] = [0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00]
        guard let key = Data(base64Encoded: key), let signature = Data(base64Encoded: signature),
              key.count == prefix.count + 32, key.starts(with: prefix), signature.count == 64,
              let publicKey = try? Curve25519.Signing.PublicKey(rawRepresentation: key.dropFirst(prefix.count)) else {
            return false
        }
        return publicKey.isValidSignature(signature, for: message)
    }

    // MARK: Values

    private static func trimmed(_ value: String) -> String {
        value.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func validID(_ value: String) -> Bool {
        let bytes = Array(value.utf8)
        func word(_ c: UInt8) -> Bool { (48...57).contains(c) || (65...90).contains(c) || (97...122).contains(c) }
        return (1...64).contains(bytes.count) && word(bytes[0]) && bytes.allSatisfy { word($0) || "._-".utf8.contains($0) }
    }

    private static func valid(_ type: RuleType, _ value: String) -> Bool {
        guard !value.isEmpty, value.utf16.count <= 253, !value.contains(where: { $0 == "\n" || $0 == "\r" || $0 == "," || $0 == "\r\n" }) else {
            return false
        }
        switch type {
        case .domain, .domainSuffix, .domainKeyword:
            let name = value.hasPrefix(".") ? String(value.dropFirst()) : value
            let labels = name.lowercased().split(separator: ".", omittingEmptySubsequences: false)
            guard labels.count >= 2, let last = labels.last, (2...63).contains(last.utf8.count),
                  last.utf8.allSatisfy({ (97...122).contains($0) }) else { return false }
            return labels.allSatisfy { label in
                (1...63).contains(label.utf8.count) && label.first != "-" && label.last != "-" &&
                    label.utf8.allSatisfy { (97...122).contains($0) || (48...57).contains($0) || $0 == 45 }
            }
        case .ipCIDR, .ipCIDR6:
            return RuleSets.validCIDR(value)
        case .processName:
            return value.utf8.count <= 160 && value.utf8.allSatisfy {
                (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || "_.$-".utf8.contains($0)
            }
        }
    }

    private static func hex(_ digest: some Sequence<UInt8>) -> String {
        digest.map { byte in
            let text = String(byte, radix: 16)
            return text.count == 1 ? "0" + text : text
        }.joined()
    }

    // MARK: Installing

    /// What confirming an import would change, shown before it happens.
    public struct Review: Sendable {
        public struct Capability: Hashable, Sendable {
            public let type: RuleType
            public let action: Action
            public let before: Int
            public let after: Int
        }

        public let previous: PolicyPack?
        public let next: PolicyPack
        public let capabilities: [Capability]
        public let added: [Rule]
        public let removed: [Rule]

        /// A newer version only, and a pinned publisher key cannot change.
        public init(previous: PolicyPack?, next: PolicyPack) throws {
            if let previous {
                guard previous.id == next.id, next.version > previous.version else {
                    throw ImportFailure("版本必须高于已安装版本")
                }
                if let signed = previous.signature, next.signature?.publicKey != signed.publicKey {
                    throw ImportFailure("签名密钥与已安装版本不符")
                }
            }
            self.previous = previous
            self.next = next
            func counts(_ rules: [Rule]) -> [String: Int] {
                Set(rules).reduce(into: [:]) { $0["\($1.type.rawValue) \($1.action.rawValue)", default: 0] += 1 }
            }
            let before = counts(previous?.rules ?? []), after = counts(next.rules)
            capabilities = RuleType.allCases.flatMap { type in
                Action.allCases.compactMap { action in
                    let key = "\(type.rawValue) \(action.rawValue)"
                    let old = before[key] ?? 0, new = after[key] ?? 0
                    return old == 0 && new == 0 ? nil : Capability(type: type, action: action, before: old, after: new)
                }
            }
            // Occurrences, so a repeated row that goes away is still listed.
            func without(_ rules: [Rule], _ other: [Rule]) -> [Rule] {
                var left = other.reduce(into: [Rule: Int]()) { $0[$1, default: 0] += 1 }
                return rules.filter { rule in
                    guard let count = left[rule], count > 0 else { return true }
                    left[rule] = count - 1
                    return false
                }
            }
            added = without(next.rules, previous?.rules ?? [])
            removed = without(previous?.rules ?? [], next.rules)
        }
    }

    /// The rules of the active modules in Android's order, each declaration once.
    public static func activeRules(_ packs: [PolicyPack]) -> [Rule] {
        var seen = Set<Rule>()
        return packs.filter(\.active).sorted { $0.id < $1.id }.flatMap(\.rules).filter { seen.insert($0).inserted }
    }
}

/// Only objects, arrays, strings and integers, without duplicate keys or anything JSON forbids.
private struct StrictJSON {
    private struct Invalid: Error {}
    private let text: [UInt8]
    private var index = 0

    init(_ text: [UInt8]) { self.text = text }

    mutating func document() throws -> NodeValue {
        let value = try value(0)
        space()
        guard index == text.count else { throw Invalid() }
        return value
    }

    private mutating func space() {
        while index < text.count, [9, 10, 13, 32].contains(text[index]) { index += 1 }
    }

    private mutating func peek() throws -> UInt8 {
        space()
        guard index < text.count else { throw Invalid() }
        return text[index]
    }

    private mutating func expect(_ byte: Character) throws {
        guard try peek() == byte.asciiValue else { throw Invalid() }
        index += 1
    }

    /// True after consuming `close`; otherwise a comma is consumed before every member but the first.
    private mutating func end(_ close: Character, first: Bool) throws -> Bool {
        if try peek() == close.asciiValue {
            index += 1
            return true
        }
        if !first { try expect(",") }
        return false
    }

    private mutating func value(_ depth: Int) throws -> NodeValue {
        guard depth <= 4 else { throw Invalid() }
        switch try peek() {
        case UInt8(ascii: "{"):
            index += 1
            var fields = Fields()
            while try !end("}", first: fields.isEmpty) {
                let key = try string()
                try expect(":")
                guard fields[key] == nil, fields.count < 8 else { throw Invalid() }
                fields[key] = try value(depth + 1)
            }
            return .map(fields)
        case UInt8(ascii: "["):
            index += 1
            var items: [NodeValue] = []
            while try !end("]", first: items.isEmpty) {
                guard items.count < PolicyPack.maxRules else { throw Invalid() }
                items.append(try value(depth + 1))
            }
            return .list(items)
        case UInt8(ascii: "\""):
            return .string(try string())
        default:
            let start = index
            while index < text.count, text[index] == 45 || (48...57).contains(text[index]) { index += 1 }
            let literal = String(decoding: text[start..<index], as: UTF8.self)
            guard let number = Int(literal), String(number) == literal else { throw Invalid() }
            return .int(number)
        }
    }

    private mutating func string() throws -> String {
        try expect("\"")
        let start = index - 1
        while index < text.count, text[index] != UInt8(ascii: "\"") {
            guard text[index] >= 0x20 else { throw Invalid() }
            index += text[index] == UInt8(ascii: "\\") ? 2 : 1
        }
        guard index < text.count else { throw Invalid() }
        index += 1
        // Foundation checks the escapes and surrogate pairs.
        guard let decoded = try? JSONSerialization.jsonObject(with: Data(text[start..<index]), options: .fragmentsAllowed) as? String else {
            throw Invalid()
        }
        return decoded
    }
}
