import Foundation

/// A bounded JSON reader. Client configurations are hand-edited: sing-box and Xray both load files
/// with comments and trailing commas, which `relaxed` accepts. Duplicate keys are refused.
public struct RelaxedJSON {
    private static let maxDepth = 40
    private static let maxNodes = 150_000
    private static let maxBytes = 5 * 1024 * 1024

    private let bytes: [UInt8]
    private let relaxed: Bool
    private var index = 0
    private var remaining = maxNodes

    private init(_ text: String, relaxed: Bool) {
        bytes = Array(text.utf8)
        self.relaxed = relaxed
    }

    private static var failure: ImportFailure { ImportFailure("JSON 配置格式无效或超过安全解析限制") }

    /// A strict object, as a share link carries it.
    public static func object(_ text: String) throws -> Fields {
        guard let fields = try parse(text, relaxed: false).fields else { throw failure }
        return fields
    }

    /// An object or list, as configuration files are written.
    public static func document(_ text: String) throws -> NodeValue { try parse(text, relaxed: true) }

    private static func parse(_ text: String, relaxed: Bool) throws -> NodeValue {
        guard text.utf8.count <= maxBytes else { throw failure }
        var reader = RelaxedJSON(text, relaxed: relaxed)
        try reader.skipSpace()
        guard reader.peek == UInt8(ascii: "{") || (relaxed && reader.peek == UInt8(ascii: "[")) else { throw failure }
        let result = try reader.value(0)
        try reader.skipSpace()
        guard reader.index == reader.bytes.count else { throw failure }
        return result
    }

    private var peek: UInt8? { index < bytes.count ? bytes[index] : nil }

    private mutating func skipSpace() throws {
        while let byte = peek {
            if byte == 0x20 || byte == 0x09 || byte == 0x0D || byte == 0x0A {
                index += 1
            } else if relaxed, byte == UInt8(ascii: "/"), index + 1 < bytes.count {
                if bytes[index + 1] == UInt8(ascii: "/") {
                    while let next = peek, next != 0x0D, next != 0x0A { index += 1 }
                } else if bytes[index + 1] == UInt8(ascii: "*") {
                    var cursor = index + 2
                    while cursor + 1 < bytes.count, !(bytes[cursor] == UInt8(ascii: "*") && bytes[cursor + 1] == UInt8(ascii: "/")) { cursor += 1 }
                    guard cursor + 1 < bytes.count else { throw Self.failure }
                    index = cursor + 2
                } else {
                    return
                }
            } else {
                return
            }
        }
    }

    private mutating func value(_ depth: Int) throws -> NodeValue {
        remaining -= 1
        guard depth <= Self.maxDepth, remaining >= 0 else { throw Self.failure }
        try skipSpace()
        switch peek {
        case UInt8(ascii: "{"): return try objectValue(depth + 1)
        case UInt8(ascii: "["): return try arrayValue(depth + 1)
        case UInt8(ascii: "\""): return .string(try stringValue())
        case UInt8(ascii: "t"): return try literal("true", .bool(true))
        case UInt8(ascii: "f"): return try literal("false", .bool(false))
        case UInt8(ascii: "n"): return try literal("null", .null)
        default: return try numberValue()
        }
    }

    private mutating func objectValue(_ depth: Int) throws -> NodeValue {
        guard depth <= Self.maxDepth else { throw Self.failure }
        index += 1
        var result = Fields()
        try skipSpace()
        if peek == UInt8(ascii: "}") {
            index += 1
            return .map(result)
        }
        while true {
            try skipSpace()
            if relaxed, peek == UInt8(ascii: "}") {
                index += 1
                return .map(result)
            }
            guard peek == UInt8(ascii: "\"") else { throw Self.failure }
            let key = try stringValue()
            try skipSpace()
            guard peek == UInt8(ascii: ":") else { throw Self.failure }
            index += 1
            guard result[key] == nil else { throw Self.failure }
            result[key] = try value(depth)
            try skipSpace()
            if peek == UInt8(ascii: ",") {
                index += 1
            } else if peek == UInt8(ascii: "}") {
                index += 1
                return .map(result)
            } else {
                throw Self.failure
            }
        }
    }

    private mutating func arrayValue(_ depth: Int) throws -> NodeValue {
        guard depth <= Self.maxDepth else { throw Self.failure }
        index += 1
        var result: [NodeValue] = []
        try skipSpace()
        if peek == UInt8(ascii: "]") {
            index += 1
            return .list(result)
        }
        while true {
            try skipSpace()
            if relaxed, peek == UInt8(ascii: "]") {
                index += 1
                return .list(result)
            }
            result.append(try value(depth))
            try skipSpace()
            if peek == UInt8(ascii: ",") {
                index += 1
            } else if peek == UInt8(ascii: "]") {
                index += 1
                return .list(result)
            } else {
                throw Self.failure
            }
        }
    }

    private mutating func stringValue() throws -> String {
        index += 1
        var output: [UInt8] = []
        while let byte = peek {
            index += 1
            if byte == UInt8(ascii: "\"") {
                return String(decoding: output, as: UTF8.self)
            }
            guard byte >= 0x20 else { throw Self.failure }
            guard byte == UInt8(ascii: "\\") else {
                output.append(byte)
                continue
            }
            guard let escaped = peek else { throw Self.failure }
            index += 1
            switch escaped {
            case UInt8(ascii: "\""), UInt8(ascii: "\\"), UInt8(ascii: "/"): output.append(escaped)
            case UInt8(ascii: "b"): output.append(0x08)
            case UInt8(ascii: "f"): output.append(0x0C)
            case UInt8(ascii: "n"): output.append(0x0A)
            case UInt8(ascii: "r"): output.append(0x0D)
            case UInt8(ascii: "t"): output.append(0x09)
            case UInt8(ascii: "u"):
                var code = try hex()
                // A lone escaped surrogate must not turn into a replacement character.
                if (0xD800...0xDBFF).contains(code) {
                    guard peek == UInt8(ascii: "\\"), index + 1 < bytes.count, bytes[index + 1] == UInt8(ascii: "u") else { throw Self.failure }
                    index += 2
                    let low = try hex()
                    guard (0xDC00...0xDFFF).contains(low) else { throw Self.failure }
                    code = 0x10000 + ((code - 0xD800) << 10) + (low - 0xDC00)
                }
                guard let scalar = Unicode.Scalar(code) else { throw Self.failure }
                output.append(contentsOf: Array(String(Character(scalar)).utf8))
            default: throw Self.failure
            }
        }
        throw Self.failure
    }

    private mutating func hex() throws -> UInt32 {
        guard index + 4 <= bytes.count else { throw Self.failure }
        let text = String(decoding: bytes[index..<index + 4], as: UTF8.self)
        guard text.allSatisfy(\.isHexDigit), let code = UInt32(text, radix: 16) else { throw Self.failure }
        index += 4
        return code
    }

    private mutating func literal(_ token: String, _ result: NodeValue) throws -> NodeValue {
        let expected = Array(token.utf8)
        guard index + expected.count <= bytes.count, Array(bytes[index..<index + expected.count]) == expected else { throw Self.failure }
        index += expected.count
        return result
    }

    private mutating func digits() throws {
        guard let first = peek, (48...57).contains(first) else { throw Self.failure }
        while let byte = peek, (48...57).contains(byte) { index += 1 }
    }

    private mutating func numberValue() throws -> NodeValue {
        let start = index
        if peek == UInt8(ascii: "-") { index += 1 }
        if peek == UInt8(ascii: "0") { index += 1 } else { try digits() }
        var floating = false
        if peek == UInt8(ascii: ".") {
            floating = true
            index += 1
            try digits()
        }
        if peek == UInt8(ascii: "e") || peek == UInt8(ascii: "E") {
            floating = true
            index += 1
            if peek == UInt8(ascii: "+") || peek == UInt8(ascii: "-") { index += 1 }
            try digits()
        }
        let text = String(decoding: bytes[start..<index], as: UTF8.self)
        if !floating, let value = Int(text) { return .int(value) }
        guard let value = Double(text), value.isFinite else { throw Self.failure }
        return .double(value)
    }
}
