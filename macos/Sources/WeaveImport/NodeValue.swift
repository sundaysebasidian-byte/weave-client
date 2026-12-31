import Foundation

/// One value of a configuration. JSON and the Android converters are loose about types,
/// so a closed enum keeps the two platforms' conversions identical.
public indirect enum NodeValue: Equatable, Sendable {
    case null
    case bool(Bool)
    case int(Int)
    case double(Double)
    case string(String)
    case list([NodeValue])
    case map(Fields)

    public init(_ value: String?) { self = value.map(NodeValue.string) ?? .null }
    public init(_ value: Int?) { self = value.map(NodeValue.int) ?? .null }
    public init(_ value: Bool?) { self = value.map(NodeValue.bool) ?? .null }
    public init(_ value: [String]) { self = .list(value.map(NodeValue.string)) }
    public init(_ value: [Int]) { self = .list(value.map(NodeValue.int)) }
    public init(_ value: Fields?) { self = value.map(NodeValue.map) ?? .null }

    /// The spelling a scalar has when a reader asks for text.
    var text: String? {
        switch self {
        case let .string(value):
            return value.unicodeScalars.allSatisfy { CharacterSet.whitespacesAndNewlines.contains($0) } ? nil : value
        case let .int(value): return String(value)
        case let .bool(value): return value ? "true" : "false"
        case let .double(value):
            if value == value.rounded(), abs(value) < 1e15 { return String(Int64(value)) }
            return String(value)
        default: return nil
        }
    }

    public var string: String? { if case let .string(value) = self { value } else { nil } }
    public var fields: Fields? { if case let .map(value) = self { value } else { nil } }
    public var items: [NodeValue]? { if case let .list(value) = self { value } else { nil } }
}

extension NodeValue: ExpressibleByStringLiteral, ExpressibleByIntegerLiteral, ExpressibleByBooleanLiteral {
    public init(stringLiteral value: String) { self = .string(value) }
    public init(integerLiteral value: Int) { self = .int(value) }
    public init(booleanLiteral value: Bool) { self = .bool(value) }
}

/// An ordered object. Written order is kept so converted nodes read like hand-written ones.
public struct Fields: Equatable, Sendable, ExpressibleByDictionaryLiteral {
    public private(set) var keys: [String] = []
    private var values: [String: NodeValue] = [:]

    public init() {}

    public init(dictionaryLiteral elements: (String, NodeValue)...) {
        for (key, value) in elements { self[key] = value }
    }

    public subscript(key: String) -> NodeValue? {
        get { values[key] }
        set {
            if let newValue {
                if values.updateValue(newValue, forKey: key) == nil { keys.append(key) }
            } else if values.removeValue(forKey: key) != nil {
                keys.removeAll { $0 == key }
            }
        }
    }

    public var isEmpty: Bool { keys.isEmpty }
    public var count: Int { keys.count }
    public var pairs: [(String, NodeValue)] { keys.map { ($0, values[$0]!) } }

    public static func == (left: Fields, right: Fields) -> Bool { left.values == right.values }

    public mutating func merge(_ other: Fields) {
        for (key, value) in other.pairs { self[key] = value }
    }

    // Providers are loose about types: a port may be "443", a flag may be 1 and a list may be one
    // string. Every reader goes through these accessors instead of handling that on its own.

    public func text(_ names: String...) -> String? { text(names) }
    func text(_ names: [String]) -> String? {
        for name in names { if let found = values[name]?.text { return found } }
        return nil
    }

    public func int(_ names: String...) -> Int? {
        text(names).flatMap { Int($0.trimmingCharacters(in: .whitespacesAndNewlines)) }
    }

    public func flag(_ names: String...) -> Bool { text(names).map(isTrue) == true }

    public func obj(_ name: String) -> Fields? { values[name]?.fields }

    public func objects(_ name: String) -> [Fields] { values[name]?.items?.compactMap(\.fields) ?? [] }

    /// A list, or one string that separates its members with commas.
    public func strings(_ names: String...) -> [String] {
        for name in names {
            var result: [String] = []
            if case let .list(items) = values[name] {
                for item in items {
                    switch item {
                    case .string, .int, .double:
                        let value = (item.string ?? item.text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                        if !value.isEmpty { result.append(value) }
                    default: break
                    }
                }
            } else if let value = text([name]) {
                result = value.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
            }
            if !result.isEmpty { return result }
        }
        return []
    }

    /// HTTP header names have no fixed spelling in configuration files.
    public func headers() -> Fields {
        var result = Fields()
        for (key, value) in pairs {
            let first: NodeValue? = if case let .list(items) = value { items.first } else { value }
            guard let text = first?.string, text.contains(where: { !$0.isWhitespace }) else { continue }
            result[key.lowercased() == "host" ? "Host" : key] = .string(text)
        }
        return result
    }
}

func isTrue(_ value: String) -> Bool {
    value == "1" || value.lowercased() == "true" || value.lowercased() == "yes"
}

extension NodeValue {
    /// JSON, which every YAML reader accepts as a flow node.
    public var json: String {
        var output = ""
        write(to: &output)
        return output
    }

    private func write(to output: inout String) {
        switch self {
        case .null: output += "null"
        case let .bool(value): output += value ? "true" : "false"
        case let .int(value): output += String(value)
        case let .double(value): output += value.isFinite ? String(value) : "null"
        case let .string(value): Self.quote(value, to: &output)
        case let .list(items):
            output += "["
            for (index, item) in items.enumerated() {
                if index > 0 { output += ", " }
                item.write(to: &output)
            }
            output += "]"
        case let .map(fields):
            output += "{"
            for (index, pair) in fields.pairs.enumerated() {
                if index > 0 { output += ", " }
                Self.quote(pair.0, to: &output)
                output += ": "
                pair.1.write(to: &output)
            }
            output += "}"
        }
    }

    private static func quote(_ value: String, to output: inout String) {
        output += "\""
        for scalar in value.unicodeScalars {
            switch scalar {
            case "\"": output += "\\\""
            case "\\": output += "\\\\"
            case "\n": output += "\\n"
            case "\r": output += "\\r"
            case "\t": output += "\\t"
            default:
                // YAML rejects these raw even inside quotes.
                if scalar.value < 0x20 || (0x7F...0x9F).contains(scalar.value) || scalar.value == 0x2028
                    || scalar.value == 0x2029 || scalar.value == 0xFEFF || scalar.value == 0xFFFE || scalar.value == 0xFFFF {
                    let hex = String(scalar.value, radix: 16)
                    output += "\\u" + String(repeating: "0", count: 4 - hex.count) + hex
                } else {
                    output.unicodeScalars.append(scalar)
                }
            }
        }
        output += "\""
    }
}
