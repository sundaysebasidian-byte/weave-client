import Foundation

/// What a `proxy-providers` entry does to its nodes, applied once at import in the core's order:
/// filters, then fixed values, then renaming. Mirrors Android's ProviderRules.
public struct ProviderRules: Sendable {
    public private(set) var headers: [String: [String]] = [:]
    private var filters: [NSRegularExpression] = []
    private var excludes: [NSRegularExpression] = []
    private var excludedTypes: Set<String> = []
    private var fixed = Fields()
    private var renames: [(NSRegularExpression, String)] = []
    private var prefix = ""
    private var suffix = ""

    private static let valueOverrides = [
        "tfo", "mptcp", "udp", "udp-over-tcp", "up", "down", "dialer-proxy", "skip-cert-verify", "name-cert-verify", "ip-version",
    ]

    public init(_ provider: Fields) throws {
        let overrides: Fields
        switch provider["override"] {
        case nil, .null: overrides = Fields()
        case let .map(fields): overrides = fields
        default: throw Self.unsupported
        }
        if let expression = overrides["override-expr"], expression != .null { throw Self.unsupported }
        if let dialer = provider.text("dialer-proxy") { fixed["dialer-proxy"] = .string(dialer) }
        for key in Self.valueOverrides { if let value = overrides[key], value != .null { fixed[key] = value } }
        for (name, value) in provider.obj("header")?.pairs ?? [] {
            let values = (value.items ?? [value]).compactMap(\.text)
            if !values.isEmpty { headers[name] = values }
        }
        filters = try Self.patterns(provider.text("filter"))
        excludes = try Self.patterns(provider.text("exclude-filter"))
        excludedTypes = Set((provider.text("exclude-type") ?? "").lowercased().split(separator: "|")
            .map { $0.trimmingCharacters(in: .whitespaces) })
        renames = try overrides.objects("proxy-name").map {
            (try Self.compile($0.text("pattern") ?? ""), Self.template($0["target"]?.string ?? $0["target"]?.text ?? ""))
        }
        prefix = overrides["additional-prefix"]?.string ?? overrides["additional-prefix"]?.text ?? ""
        suffix = overrides["additional-suffix"]?.string ?? overrides["additional-suffix"]?.text ?? ""
    }

    public struct Outcome: Sendable {
        public let index: Int
        public let name: String
    }

    /// Values every kept node gets.
    public var values: Fields { fixed }

    /// Which nodes stay, in the order the filters give them, and what they are called afterwards.
    public func select(_ nodes: [(name: String, type: String)]) -> [Outcome] {
        let candidates = nodes.indices.filter { index in
            !excludedTypes.contains(nodes[index].type.lowercased()) && !excludes.contains { Self.finds($0, nodes[index].name) }
        }
        var chosen = candidates
        if !filters.isEmpty {
            var taken = Set<Int>()
            chosen = filters.flatMap { filter in
                candidates.filter { !taken.contains($0) && Self.finds(filter, nodes[$0].name) && taken.insert($0).inserted }
            }
        }
        return chosen.map { index in
            var name = nodes[index].name
            for (pattern, target) in renames {
                name = pattern.stringByReplacingMatches(in: name, range: NSRange(name.startIndex..., in: name), withTemplate: target)
            }
            return Outcome(index: index, name: prefix + name + suffix)
        }
    }

    private static func finds(_ pattern: NSRegularExpression, _ name: String) -> Bool {
        pattern.firstMatch(in: name, range: NSRange(name.startIndex..., in: name)) != nil
    }

    private static func patterns(_ value: String?) throws -> [NSRegularExpression] {
        try value?.components(separatedBy: "`").map(compile) ?? []
    }

    private static func compile(_ pattern: String) throws -> NSRegularExpression {
        // An empty pattern matches everything in the core; NSRegularExpression refuses it.
        do { return try NSRegularExpression(pattern: pattern.isEmpty ? "(?:)" : pattern) }
        catch { throw ImportFailure("节点集合的过滤条件无法识别") }
    }

    /// The core writes `$1`, `${1}`, `$&` and `$$`; NSRegularExpression only knows `$1`.
    private static func template(_ target: String) -> String {
        var result = ""
        var rest = target[...]
        while let first = rest.first {
            if first == "\\" { result += "\\\\"; rest.removeFirst(); continue }
            guard first == "$" else { result.append(first); rest.removeFirst(); continue }
            rest.removeFirst()
            if rest.first == "$" { result += "\\$"; rest.removeFirst(); continue }
            if rest.first == "&" { result += "$0"; rest.removeFirst(); continue }
            if rest.first == "{", let end = rest.firstIndex(of: "}"), let number = Int(rest[rest.index(after: rest.startIndex)..<end]) {
                result += "$\(number)"
                rest = rest[rest.index(after: end)...]
                continue
            }
            result += rest.first?.isNumber == true ? "$" : "\\$"
        }
        return result
    }

    private static var unsupported: ImportFailure { ImportFailure("节点集合包含暂不支持的覆盖字段") }
}
