import Foundation

/// Android's combined rules: `&`, `|`, `!` and brackets over domains, `tcp`/`udp`, ports and a
/// narrow domain pattern. Only predicates generated here reach the core, never the user's text.
public struct RouteExpression: Sendable {
    public static let maxLength = 253

    /// The condition in the core's spelling, without an exit.
    public let core: String
    private let test: @Sendable (String, String?, Int?) -> Bool

    public func matches(_ host: String, transport: String? = nil, port: Int? = nil) -> Bool {
        test(host, transport, port)
    }

    public init?(_ value: String) {
        guard (1...Self.maxLength).contains(value.utf8.count),
              value.utf8.allSatisfy({ $0 >= 32 && $0 <= 126 && $0 != UInt8(ascii: ",") }) else { return nil }
        var parser = Parser(text: Array(value.utf8))
        guard let term = try? parser.read() else { return nil }
        core = term.core
        test = term.test
    }

    private struct Invalid: Error {}

    private struct Term {
        let core: String
        let test: @Sendable (String, String?, Int?) -> Bool
    }

    /// Fixed-width, anchored DNS labels only: no quantifiers, groups or alternations.
    private struct DomainPattern: Sendable {
        enum Slot: Equatable, Sendable { case alphanumeric, letter, digit, exact(UInt8) }
        let slots: [Slot]

        init?(_ pattern: String) {
            let text = Array(pattern.utf8)
            guard (4...128).contains(text.count), text.first == UInt8(ascii: "^"), text.last == UInt8(ascii: "$") else { return nil }
            let tokens: [(String, Slot)] = [("[a-z0-9]", .alphanumeric), ("[a-z]", .letter), ("[0-9]", .digit),
                                            ("\\.", .exact(UInt8(ascii: ".")))]
            var slots: [Slot] = [], index = 1, width = 0, labels = 1
            while index < text.count - 1 {
                if let (token, slot) = tokens.first(where: { text[index...].starts(with: Array($0.0.utf8)) }) {
                    if slot == .exact(UInt8(ascii: ".")) {
                        guard width > 0 else { return nil }
                        labels += 1
                        width = 0
                    } else {
                        width += 1
                    }
                    slots.append(slot)
                    index += token.utf8.count
                } else {
                    let c = text[index]
                    guard (97...122).contains(c) || (48...57).contains(c) || c == UInt8(ascii: "-") else { return nil }
                    width += 1
                    slots.append(.exact(c))
                    index += 1
                }
                guard width <= 63 else { return nil }
            }
            guard labels >= 2, width > 0 else { return nil }
            self.slots = slots
        }

        func matches(_ host: String) -> Bool {
            let text = Array(host.utf8)
            guard text.count == slots.count else { return false }
            return zip(text, slots).allSatisfy { c, slot in
                switch slot {
                case .alphanumeric: (97...122).contains(c) || (48...57).contains(c)
                case .letter: (97...122).contains(c)
                case .digit: (48...57).contains(c)
                case let .exact(expected): c == expected
                }
            }
        }
    }

    private struct Parser {
        let text: [UInt8]
        var index = 0
        var nodes = 0

        init(text: [UInt8]) { self.text = text }

        mutating func read() throws -> Term {
            let term = try disjunction(0)
            spaces()
            guard index == text.count else { throw Invalid() }
            return term
        }

        private mutating func spaces() {
            while index < text.count, text[index] == UInt8(ascii: " ") { index += 1 }
        }

        private mutating func take(_ character: Character) -> Bool {
            spaces()
            guard index < text.count, text[index] == character.asciiValue else { return false }
            index += 1
            return true
        }

        private mutating func node(_ core: String, _ test: @escaping @Sendable (String, String?, Int?) -> Bool) throws -> Term {
            nodes += 1
            guard nodes <= 24 else { throw Invalid() }
            return Term(core: core, test: test)
        }

        private mutating func disjunction(_ depth: Int) throws -> Term {
            var result = try conjunction(depth)
            while take("|") {
                let left = result, right = try conjunction(depth)
                result = try node("OR,((\(left.core)),(\(right.core)))") { left.test($0, $1, $2) || right.test($0, $1, $2) }
            }
            return result
        }

        private mutating func conjunction(_ depth: Int) throws -> Term {
            var result = try unary(depth)
            while take("&") {
                let left = result, right = try unary(depth)
                result = try node("AND,((\(left.core)),(\(right.core)))") { left.test($0, $1, $2) && right.test($0, $1, $2) }
            }
            return result
        }

        private mutating func unary(_ depth: Int) throws -> Term {
            guard depth <= 6 else { throw Invalid() }
            if take("!") {
                let child = try unary(depth + 1)
                return try node("NOT,((\(child.core)))") { !child.test($0, $1, $2) }
            }
            if take("(") {
                let inner = try disjunction(depth + 1)
                guard take(")") else { throw Invalid() }
                return inner
            }
            spaces()
            let start = index
            let separators = Array(" &|!()".utf8)
            while index < text.count, !separators.contains(text[index]) { index += 1 }
            guard start < index else { throw Invalid() }
            return try leaf(String(decoding: text[start..<index], as: UTF8.self))
        }

        private mutating func leaf(_ token: String) throws -> Term {
            if token == "tcp" || token == "udp" {
                return try node("NETWORK,\(token.uppercased())") { _, transport, _ in transport?.lowercased() == token }
            }
            if token.hasPrefix("port:") {
                let range = String(token.dropFirst(5))
                let bounds = range.split(separator: "-").compactMap { Int($0) }
                // Without leading zeros, as the core and Android read it.
                guard RuleSets.validPorts(range), bounds.allSatisfy({ $0 > 0 }),
                      bounds.map(String.init).joined(separator: "-") == range else { throw Invalid() }
                let low = bounds[0], high = bounds.last!
                return try node("DST-PORT,\(low == high ? "\(low)" : "\(low)-\(high)")") { _, _, port in
                    port.map { $0 >= low && $0 <= high } ?? false
                }
            }
            if token.hasPrefix("re:") {
                let expression = String(token.dropFirst(3))
                guard let pattern = DomainPattern(expression) else { throw Invalid() }
                return try node("DOMAIN-REGEX,\(expression)") { host, _, _ in pattern.matches(host) }
            }
            let below = token.hasPrefix("*."), suffix = token.hasPrefix("+.")
            let host = below || suffix ? String(token.dropFirst(2)) : token
            guard Self.isDomain(host) else { throw Invalid() }
            if below {
                return try node("AND,((DOMAIN-SUFFIX,\(host)),(NOT,((DOMAIN,\(host)))))") { name, _, _ in name.hasSuffix("." + host) }
            }
            if suffix {
                return try node("DOMAIN-SUFFIX,\(host)") { name, _, _ in name == host || name.hasSuffix("." + host) }
            }
            return try node("DOMAIN,\(host)") { name, _, _ in name == host }
        }

        private static func isDomain(_ value: String) -> Bool {
            let labels = value.split(separator: ".", omittingEmptySubsequences: false)
            guard labels.count >= 2, let last = labels.last, (2...63).contains(last.utf8.count),
                  last.utf8.allSatisfy({ (97...122).contains($0) }) else { return false }
            return labels.allSatisfy { label in
                (1...63).contains(label.utf8.count) && label.first != "-" && label.last != "-" &&
                    label.utf8.allSatisfy { (97...122).contains($0) || (48...57).contains($0) || $0 == 45 }
            }
        }
    }
}
