import Foundation

/// A message with its values kept apart, so the app can show it in the chosen language.
public struct ImportFailure: Error, Equatable, Sendable, LocalizedError {
    public let template: String
    public let arguments: [String]
    public init(_ template: String, _ arguments: String...) {
        self.template = template
        self.arguments = arguments
    }
    public var errorDescription: String? {
        var text = template
        for argument in arguments {
            if let range = text.range(of: "%@") { text.replaceSubrange(range, with: argument) }
        }
        return text
    }
}

/// Why one entry of a subscription was left out.
public enum SkipReason: String, Codable, Sendable {
    /// The entry cannot be read as a node at all.
    case malformed
    /// A protocol that neither the importer nor the core knows.
    case unknownProtocol = "protocol"
    /// A server, port, password or similar is missing or unusable.
    case incomplete
    /// Known protocol, but an option without which it cannot connect is not available in the core.
    case option
}

/// `name` is the label the provider gave the node. Never raw text, which may hold a password.
public struct SkippedNode: Equatable, Sendable {
    public let name: String?
    public let reason: SkipReason
    public init(_ name: String?, _ reason: SkipReason) {
        self.name = name.map { String($0.prefix(80)) }
        self.reason = reason
    }
}

/// One entry cannot be used. Readers record it and carry on with the rest of the subscription.
struct NodeRejected: Error {
    let reason: SkipReason
    let failure: ImportFailure
    init(_ reason: SkipReason, _ template: String, _ arguments: String...) {
        self.reason = reason
        var text = ImportFailure(template)
        if arguments.count == 1 { text = ImportFailure(template, arguments[0]) }
        if arguments.count == 2 { text = ImportFailure(template, arguments[0], arguments[1]) }
        failure = text
    }
}

/// The profile signs in with a user name that it does not contain.
public struct OpenVPNAccountNeeded: Error, LocalizedError {
    public var errorDescription: String? { "这份 OpenVPN 配置需要用户名和密码" }
}

/// What the core accepts for each outbound type that Weave writes itself. This table is the only
/// place that knows core-specific spellings.
enum CoreProtocol: String {
    case shadowsocks = "ss", shadowsocksR = "ssr", socks5, http, vmess, vless, trojan, anytls
    case hysteria, hysteria2, tuic, wireguard, snell, mieru, ssh, openvpn, tailscale

    var type: String { rawValue }

    /// The key holding the TLS server name. The core ignores the wrong spelling without a warning.
    var serverNameKey: String? {
        switch self {
        case .http, .trojan, .anytls, .hysteria, .hysteria2, .tuic: "sni"
        case .vmess, .vless: "servername"
        default: nil
        }
    }
    /// The protocol also exists without TLS, so TLS has to be switched on.
    var optionalTLS: Bool { [.socks5, .http, .vmess, .vless].contains(self) }
    /// The core refuses UDP through the node unless the node asks for it.
    var udpSwitch: Bool {
        [.shadowsocks, .shadowsocksR, .vmess, .vless, .trojan, .anytls, .wireguard, .mieru, .openvpn, .tailscale].contains(self)
    }
    /// The TLS client can imitate a browser.
    var clientFingerprint: Bool { [.shadowsocks, .vmess, .vless, .trojan, .anytls].contains(self) }
    /// Other protocols would ignore the keys and meet a server that only speaks REALITY.
    var reality: Bool { [.vmess, .vless, .trojan].contains(self) }
    /// Any other transport is not an error for the core: it silently connects with plain TCP.
    var transports: Set<Transport.Kind> {
        switch self {
        case .vmess: [.tcp, .http, .h2, .webSocket, .httpUpgrade, .grpc, .kcp]
        case .vless: [.tcp, .http, .h2, .webSocket, .httpUpgrade, .grpc, .xhttp]
        case .trojan: [.tcp, .webSocket, .httpUpgrade, .grpc]
        default: [.tcp]
        }
    }
}

/// One core outbound being built. Blank settings are left out, so the core applies its default.
final class ProxyNode {
    let name: String
    let proto: CoreProtocol
    private var fields: Fields

    init(_ name: String, _ proto: CoreProtocol) {
        self.name = readableText(name)
        self.proto = proto
        fields = ["name": .string(self.name), "type": .string(proto.type)]
    }

    subscript(key: String) -> NodeValue? { fields[key] }

    func set(_ key: String, _ value: NodeValue) {
        if let cleaned = Self.clean(value) { fields[key] = cleaned }
    }
    func set(_ key: String, _ value: String?) { set(key, NodeValue(value)) }
    func set(_ key: String, _ value: Int?) { set(key, NodeValue(value)) }

    func remove(_ key: String) { fields[key] = nil }

    func reject(_ reason: SkipReason, _ template: String, _ arguments: String...) -> NodeRejected {
        switch arguments.count {
        case 0: NodeRejected(reason, template)
        case 1: NodeRejected(reason, template, arguments[0])
        default: NodeRejected(reason, template, arguments[0], arguments[1])
        }
    }

    func endpoint(_ server: String?, _ port: Int?) throws {
        var host = (server ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if host.hasPrefix("["), host.hasSuffix("]") { host = String(host.dropFirst().dropLast()) }
        guard !host.isEmpty else { throw reject(.incomplete, "%@ 缺少服务器地址", name) }
        guard let port, (1...65535).contains(port) else { throw reject(.incomplete, "%@ 缺少端口", name) }
        set("server", Self.asciiHost(host))
        set("port", port)
    }

    /// Adds a setting without which the protocol cannot authenticate.
    func require(_ key: String, _ value: String?, _ template: String, _ arguments: String...) throws {
        guard let value, value.contains(where: { !$0.isWhitespace }) else {
            throw arguments.first.map { reject(.incomplete, template, $0) } ?? reject(.incomplete, template)
        }
        set(key, value)
    }

    func build() -> Fields {
        if proto.udpSwitch, fields["udp"] == nil { fields["udp"] = true }
        return fields
    }

    /// Certificates and keys are the only values whose line breaks carry meaning.
    private static func clean(_ value: NodeValue) -> NodeValue? {
        switch value {
        case .null: return nil
        case let .string(text):
            let cleaned = text.contains("-----BEGIN ")
                ? text.split(separator: "\n", omittingEmptySubsequences: false).map { readableText(String($0)) }.joined(separator: "\n")
                : readableText(text)
            return cleaned.contains(where: { !$0.isWhitespace }) ? .string(cleaned) : nil
        case let .map(fields):
            var result = Fields()
            for (key, child) in fields.pairs { if let next = clean(child) { result[key] = next } }
            return result.isEmpty ? nil : .map(result)
        case let .list(items):
            let result = items.compactMap(clean)
            return result.isEmpty ? nil : .list(result)
        default: return value
        }
    }

    private static func asciiHost(_ host: String) -> String {
        guard !host.unicodeScalars.allSatisfy({ $0.value < 0x80 }) else { return host }
        var components = URLComponents()
        components.scheme = "https"
        components.host = host
        return components.url?.host(percentEncoded: true).flatMap { $0.contains("%") ? nil : $0 } ?? Punycode.host(host)
    }
}

/// IDNA labels for host names written in their own script.
enum Punycode {
    static func host(_ host: String) -> String {
        host.precomposedStringWithCompatibilityMapping.lowercased()
            .split(whereSeparator: { ".。．｡".contains($0) })
            .map { label in
                label.unicodeScalars.allSatisfy { $0.value < 0x80 } ? String(label) : "xn--" + encode(String(label))
            }
            .joined(separator: ".")
    }

    static func encode(_ label: String) -> String {
        let input = label.unicodeScalars.map { Int($0.value) }
        var output = input.filter { $0 < 0x80 }.map { Character(Unicode.Scalar($0)!) }
        let basic = output.count
        var handled = basic
        if basic > 0 { output.append("-") }
        var next = 128, delta = 0, bias = 72
        func digit(_ value: Int) -> Character {
            Character(Unicode.Scalar(value < 26 ? 97 + value : 22 + value)!)
        }
        func adapt(_ delta: Int, _ points: Int, _ first: Bool) -> Int {
            var delta = first ? delta / 700 : delta / 2
            delta += delta / points
            var k = 0
            while delta > 455 {
                delta /= 35
                k += 36
            }
            return k + 36 * delta / (delta + 38)
        }
        while handled < input.count {
            let smallest = input.filter { $0 >= next }.min()!
            delta += (smallest - next) * (handled + 1)
            next = smallest
            for point in input {
                if point < next { delta += 1 }
                if point == next {
                    var q = delta
                    var k = 36
                    while true {
                        let t = k <= bias ? 1 : (k >= bias + 26 ? 26 : k - bias)
                        if q < t { break }
                        output.append(digit(t + (q - t) % (36 - t)))
                        q = (q - t) / (36 - t)
                        k += 36
                    }
                    output.append(digit(q))
                    bias = adapt(delta, handled + 1, handled == basic)
                    delta = 0
                    handled += 1
                }
            }
            delta += 1
            next += 1
        }
        return String(output)
    }
}

public struct ConvertedNodes: Sendable {
    public let nodes: [Fields]
    public let skipped: [SkippedNode]

    /// The core finds nodes by name and silently drops every later node with a name it already has.
    /// The first keeps its name, so references such as `dialer-proxy` still mean the same node.
    func withUniqueNames() -> ConvertedNodes {
        let names = nodes.map { $0.text("name") ?? "" }
        var written = Set(names)
        guard written.count != names.count else { return self }
        var seen = Set<String>()
        let renamed = zip(nodes, names).map { node, name -> Fields in
            if seen.insert(name).inserted { return node }
            var number = 2
            while !written.insert("\(name) (\(number))").inserted { number += 1 }
            var copy = node
            copy["name"] = .string("\(name) (\(number))")
            return copy
        }
        return ConvertedNodes(nodes: renamed, skipped: skipped)
    }
}

/// Collects usable nodes; a subscription without a single one fails with its first real reason.
struct NodeCollector {
    private static let maxLabel = 80
    private var nodes: [Fields] = []
    private var skipped: [SkippedNode] = []
    private var firstFailure: Error?

    mutating func collect(_ name: String?, _ convert: () throws -> [ProxyNode]) throws {
        do {
            nodes += try convert().map { $0.build() }
        } catch let rejected as NodeRejected {
            skip(name, rejected.reason, rejected.failure)
        } catch let failure as ImportFailure {
            skip(name, .malformed, failure)
        }
    }

    mutating func skip(_ name: String?, _ reason: SkipReason, _ failure: Error) {
        if firstFailure == nil { firstFailure = failure }
        let label = name.map { String(readableText($0).trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.maxLabel)) }
        skipped.append(SkippedNode(label?.isEmpty == false ? label : nil, reason))
    }

    func finish(_ emptyMessage: String) throws -> ConvertedNodes {
        if nodes.isEmpty { throw firstFailure ?? ImportFailure(emptyMessage) }
        return ConvertedNodes(nodes: nodes, skipped: skipped)
    }
}

/// Drops what neither YAML nor a protocol field can carry, such as control characters.
func readableText(_ value: String) -> String {
    if value.unicodeScalars.allSatisfy({ (0x20...0x7E).contains($0.value) }) { return value }
    var result = String.UnicodeScalarView()
    for scalar in value.unicodeScalars {
        let point = scalar.value
        if point == 0x0A || point == 0x0D || point == 0x85 || point == 0x2028 || point == 0x2029 { continue }
        let printable = point == 0x09 || (0x20...0x7E).contains(point) || (0xA0...0xD7FF).contains(point)
            || (0xE000...0xFFFD).contains(point) || (0x10000...0x10FFFF).contains(point)
        if printable { result.append(scalar) }
    }
    return String(result)
}

/// `+` means a space only in a query, never in a user name, password or label.
func percentDecode(_ value: String, form: Bool = false) -> String {
    if !value.contains("%"), !form || !value.contains("+") { return value }
    let prepared = form ? value.replacingOccurrences(of: "+", with: " ") : value
    var output: [UInt8] = []
    let bytes = Array(prepared.utf8)
    var index = 0
    while index < bytes.count {
        if bytes[index] == UInt8(ascii: "%") {
            guard index + 2 < bytes.count,
                  let code = UInt8(String(decoding: bytes[index + 1...index + 2], as: UTF8.self), radix: 16) else { return value }
            output.append(code)
            index += 3
        } else {
            output.append(bytes[index])
            index += 1
        }
    }
    return String(decoding: output, as: UTF8.self)
}

/// Both Base64 alphabets admit missing padding. Never repair malformed UTF-8 into credentials.
func decodeEnvelope(_ compact: String) -> String? {
    var text = compact
    let urlSafe = text.contains("-") || text.contains("_")
    if urlSafe {
        guard !text.contains("+"), !text.contains("/") else { return nil }
        text = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
    }
    while text.hasSuffix("=") { text.removeLast() }
    guard text.utf8.count % 4 != 1,
          text.utf8.allSatisfy({ (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 43 || $0 == 47 }) else { return nil }
    text += String(repeating: "=", count: (4 - text.utf8.count % 4) % 4)
    guard let data = Data(base64Encoded: text) else { return nil }
    return String(data: data, encoding: .utf8).flatMap { Data($0.utf8) == data ? $0 : nil }
}

/// Some generators percent-encode the padding of an otherwise ordinary Base64 component.
func decodeBase64Text(_ value: String) -> String? {
    decodeEnvelope(percentDecode(value.trimmingCharacters(in: .whitespacesAndNewlines)))
}

/// Preserve the first insertion order and the last value for repeated fields.
func readQuery(_ raw: String, key decodeKey: (String) -> String, value decodeValue: (String) -> String) -> Fields {
    var result = Fields()
    for part in raw.split(separator: "&", omittingEmptySubsequences: true) {
        guard let separator = part.firstIndex(of: "="), separator != part.startIndex else { continue }
        result[decodeKey(String(part[..<separator]))] = .string(decodeValue(String(part[part.index(after: separator)...])))
    }
    return result
}
