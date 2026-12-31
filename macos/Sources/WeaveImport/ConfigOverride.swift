import Foundation

/// The user's own part of the core configuration, as Android reads it. Only settings that cannot
/// weaken the tunnel are accepted: TUN, the controller, listeners, sharing and the mode stay with
/// Weave. Everything else is reported in `ignored`.
public struct ConfigOverride: Sendable {
    /// Names the setting only, never its value.
    public struct Problem: Error, Equatable, LocalizedError {
        public let path: String
        public init(_ path: String) { self.path = path }
        public var errorDescription: String? { "配置覆写无效：\(path)" }
    }

    public struct Rule: Equatable, Sendable {
        public let type: String
        public let payload: String
        public let exit: String
        public let option: String?
    }

    public struct Provider: Sendable {
        public let name: String
        public let behavior: RuleSets.Behavior
        public let payload: [String]
    }

    public static let maxBytes = 256 * 1024
    /// Keeps the override's names apart from Weave's own.
    public static let own = "own."
    public static let builtIn: Set<String> = ["DIRECT", "REJECT", "REJECT-DROP", "DEFAULT"]

    public private(set) var general = Fields()
    public private(set) var dnsFlags = Fields()
    public private(set) var policies: [(domain: String, servers: [String])] = []
    public private(set) var fakeIPFilter: [String] = []
    public private(set) var hosts: [(name: String, addresses: [String])] = []
    /// As written; the caller checks them like a subscription's nodes.
    public private(set) var proxies: [Fields] = []
    public private(set) var groups: [Fields] = []
    public private(set) var providers: [Provider] = []
    public private(set) var rules: [Rule] = []
    public private(set) var ignored: [String] = []

    /// Number of entries per section, in the order they are written.
    public var summary: [(String, Int)] {
        [("general", general.count), ("dns", dnsFlags.count + policies.count + fakeIPFilter.count), ("hosts", hosts.count),
         ("proxies", proxies.count), ("proxy-groups", groups.count), ("rule-providers", providers.count), ("rules", rules.count)]
            .filter { $0.1 > 0 }
    }

    private var ownNames: Set<String> { Set((proxies + groups).compactMap { $0["name"]?.string }) }

    /// Exits that are neither defined here nor built in: the user's own policy groups.
    public var outerGroups: [String] {
        let own = ownNames
        var seen = Set<String>()
        let used = rules.map(\.exit) + groups.flatMap { Self.names($0, "proxies") } + proxies.compactMap { $0["dialer-proxy"]?.string }
        return used.filter { !own.contains($0) && !Self.builtIn.contains($0) && seen.insert($0).inserted }
    }

    public var usedSubscriptions: [String] {
        var seen = Set<String>()
        return groups.flatMap { Self.names($0, "use") }.filter { seen.insert($0).inserted }
    }

    public var usesAllSubscriptions: Bool { groups.contains { $0["include-all-providers"] == .bool(true) } }

    public var needsGeodata: Bool {
        rules.contains { rule in
            rule.type == "GEOIP" || rule.type == "GEOSITE" || rule.payload.contains("(GEOIP,") || rule.payload.contains("(GEOSITE,")
        } || policies.contains { $0.domain.lowercased().hasPrefix("geosite:") } ||
            fakeIPFilter.contains { $0.lowercased().hasPrefix("geosite:") }
    }

    public static func names(_ fields: Fields, _ key: String) -> [String] {
        fields[key]?.items?.compactMap(\.string) ?? []
    }

    public init() {}

    /// `root` is the parsed document; `server` says whether a DNS address is an encrypted one.
    public init(_ root: Fields, server: (String) -> Bool) throws {
        for (key, value) in root.pairs {
            switch key {
            case "unified-delay", "tcp-concurrent", "disable-keep-alive":
                general[key] = .bool(try Self.flag(value, key))
            case "keep-alive-idle", "keep-alive-interval":
                general[key] = .int(try Self.number(value, key, 5...3600))
            case "dns":
                for (name, child) in try Self.map(value, key).pairs {
                    let path = "dns.\(name)"
                    switch name {
                    case "prefer-h3", "use-hosts", "use-system-hosts":
                        dnsFlags[name] = .bool(try Self.flag(child, path))
                    case "cache-algorithm":
                        dnsFlags[name] = .string(try Self.one(child, ["lru", "arc"], path))
                    case "fake-ip-filter":
                        var seen = Set<String>()
                        fakeIPFilter = try Self.list(child, path).map { try Self.dnsName($0, path) }.filter { seen.insert($0).inserted }
                    case "nameserver-policy":
                        for (domain, servers) in try Self.map(child, path).pairs {
                            let item = "\(path).\(domain)"
                            let list = try Self.list(servers, item)
                            guard list.count <= 8, list.allSatisfy(server) else { throw Problem(item) }
                            policies.append((try Self.dnsName(domain, path), list))
                        }
                    default:
                        ignored.append(path)
                    }
                }
            case "hosts", "proxies", "proxy-groups", "rule-providers", "rules":
                break
            default:
                ignored.append(key)
            }
        }
        if let value = root["hosts"] {
            hosts = try Self.map(value, "hosts").pairs.map { name, value in
                let path = "hosts.\(name)"
                let addresses = try Self.list(value, path)
                guard Self.matches(name, "_+*.-", 253), addresses.allSatisfy({ Self.matches($0, "_.:-", 253) }) else {
                    throw Problem(path)
                }
                return (name, addresses)
            }
        }
        proxies = try Self.objects(root["proxies"], "proxies")
        for proxy in proxies {
            guard let name = proxy["name"]?.string, !name.trimmingCharacters(in: .whitespaces).isEmpty,
                  proxy["type"]?.string != nil else { throw Problem("proxies") }
        }
        groups = try Self.objects(root["proxy-groups"], "proxy-groups").enumerated().map { index, group in
            try self.group(group, "proxy-groups[\(index)]")
        }
        var seen = Set<String>()
        for name in (proxies + groups).compactMap({ $0["name"]?.string }) {
            guard !Self.builtIn.contains(name), seen.insert(name).inserted else { throw Problem("name: \(name)") }
        }
        if let value = root["rule-providers"] {
            providers = try Self.map(value, "rule-providers").pairs.map { name, value in
                let path = "rule-providers.\(name)"
                let set = try Self.map(value, path)
                // Weave downloads remote lists itself, checks them and keeps the last good version.
                if let type = set["type"], type != .string("inline") { throw Problem("\(path).type") }
                guard let behavior = set["behavior"]?.string.flatMap(RuleSets.Behavior.init(rawValue:)) else {
                    throw Problem("\(path).behavior")
                }
                guard Self.matches(name, "_.-", 64) else { throw Problem(path) }
                let entries = try Self.list(set["payload"] ?? .null, "\(path).payload")
                guard entries.count <= 20_000 else { throw Problem("\(path).payload") }
                let payload = try entries.map { entry in
                    do { return try RuleSets.normalize(entry, behavior: behavior) } catch { throw Problem("\(path).payload") }
                }
                return Provider(name: name, behavior: behavior, payload: payload)
            }
        }
        if let value = root["rules"] {
            let defined = Set(providers.map(\.name))
            for (index, line) in try Self.list(value, "rules").enumerated() {
                let path = "rules[\(index)]"
                guard let rule = try Self.rule(line, path) else {
                    ignored.append(path)
                    continue
                }
                if rule.type == "RULE-SET", !defined.contains(rule.payload) { throw Problem("\(path): \(rule.payload)") }
                rules.append(rule)
            }
        }
    }

    private mutating func group(_ value: Fields, _ path: String) throws -> Fields {
        var result = Fields()
        result["name"] = .string(try Self.text(value["name"] ?? .null, "\(path).name"))
        let type = try Self.one(value["type"] ?? .null, ["select", "url-test", "fallback", "load-balance"], "\(path).type")
        result["type"] = .string(type)
        for (key, child) in value.pairs {
            let item = "\(path).\(key)"
            switch key {
            case "name", "type": break
            case "proxies", "use": result[key] = NodeValue(try Self.list(child, item))
            case "include-all", "include-all-providers":
                if try Self.flag(child, item) { result["include-all-providers"] = .bool(true) }
            case "lazy": result[key] = .bool(try Self.flag(child, item))
            case "strategy":
                result[key] = .string(try Self.one(child, ["consistent-hashing", "round-robin", "sticky-sessions"], item))
            case "url":
                let url = try Self.text(child, item)
                guard url.hasPrefix("http://") || url.hasPrefix("https://") else { throw Problem(item) }
                result[key] = .string(url)
            case "interval", "tolerance", "timeout", "max-failed-times":
                result[key] = .int(try Self.number(child, item, 0...86_400))
            case "filter", "exclude-filter", "exclude-type", "expected-status":
                result[key] = .string(try Self.text(child, item))
            default: ignored.append(item)
            }
        }
        if type != "select" {
            if result["url"] == nil { result["url"] = "https://www.gstatic.com/generate_204" }
            if result["interval"] == nil { result["interval"] = 300 }
        }
        return result
    }

    /// Nil for the catch-all rule: the default exit is chosen on the home page.
    private static func rule(_ line: String, _ path: String) throws -> Rule? {
        // The Mac has no ASN database, so `IP-ASN` cannot work.
        let addressRules: Set<String> = ["GEOIP", "IP-CIDR", "IP-CIDR6", "IP-SUFFIX", "RULE-SET"]
        let plain = addressRules.union(["DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD", "DOMAIN-REGEX",
                                        "GEOSITE", "DST-PORT", "SRC-PORT", "NETWORK"])
        let logical: Set<String> = ["AND", "OR", "NOT"]
        func part(_ text: Substring) -> String { text.trimmingCharacters(in: .whitespaces) }
        let comma = line.firstIndex(of: ",")
        let type = part(comma.map { line[..<$0] } ?? line[...]).uppercased()
        if type == "MATCH" || type == "FINAL" { return nil }
        var rest = comma.map { part(line[line.index(after: $0)...]) } ?? ""
        var option: String?
        if addressRules.contains(type), rest.hasSuffix(",no-resolve") {
            option = "no-resolve"
            rest = part(rest.dropLast(",no-resolve".count))
        }
        guard let split = rest.lastIndex(of: ","), split != rest.startIndex else { throw Problem(path) }
        let payload = part(rest[..<split]), exit = part(rest[rest.index(after: split)...])
        let valid: Bool
        if logical.contains(type) {
            // A process or rule set inside a condition would be silently wrong, so only plain conditions pass.
            let inner = payload.matches(of: #/\(([A-Z0-9-]+),/#).map { String($0.1) }
            valid = payload.hasPrefix("((") && payload.hasSuffix("))") &&
                payload.filter { $0 == "(" }.count == payload.filter { $0 == ")" }.count &&
                !inner.isEmpty && inner.allSatisfy { logical.contains($0) || plain.contains($0) && $0 != "RULE-SET" }
        } else if type == "DOMAIN-REGEX" {
            valid = true
        } else {
            valid = plain.contains(type) && !payload.contains(",")
        }
        guard valid, !exit.isEmpty, !line.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) else {
            throw Problem(path)
        }
        return Rule(type: type, payload: payload, exit: exit, option: option)
    }

    // MARK: Values

    private static func flag(_ value: NodeValue, _ path: String) throws -> Bool {
        guard case let .bool(flag) = value else { throw Problem(path) }
        return flag
    }

    private static func number(_ value: NodeValue, _ path: String, _ range: ClosedRange<Int>) throws -> Int {
        guard case let .int(number) = value, range.contains(number) else { throw Problem(path) }
        return number
    }

    private static func text(_ value: NodeValue, _ path: String) throws -> String {
        let found: String? = switch value {
        case let .string(string): string
        case let .int(number): String(number)
        case let .double(number): String(number)
        default: nil
        }
        guard let found, !found.trimmingCharacters(in: .whitespaces).isEmpty, found.utf16.count <= 2048,
              !found.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) else { throw Problem(path) }
        return found
    }

    private static func one(_ value: NodeValue, _ allowed: Set<String>, _ path: String) throws -> String {
        guard let found = value.string, allowed.contains(found) else { throw Problem(path) }
        return found
    }

    private static func list(_ value: NodeValue, _ path: String) throws -> [String] {
        let items = value.items ?? [value]
        guard !items.isEmpty else { throw Problem(path) }
        return try items.map { try text($0, path) }
    }

    private static func map(_ value: NodeValue, _ path: String) throws -> Fields {
        guard let fields = value.fields else { throw Problem(path) }
        return fields
    }

    private static func objects(_ value: NodeValue?, _ path: String) throws -> [Fields] {
        guard let value, value != .null else { return [] }
        guard let items = value.items, items.count <= 128 else { throw Problem(path) }
        return try items.enumerated().map { try map($0.element, "\(path)[\($0.offset)]") }
    }

    private static func matches(_ value: String, _ punctuation: String, _ limit: Int) -> Bool {
        (1...limit).contains(value.utf8.count) && value.utf8.allSatisfy {
            (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || punctuation.utf8.contains($0)
        }
    }

    private static func dnsName(_ value: String, _ path: String) throws -> String {
        guard matches(value, "_+*.:,!@-", 300) else { throw Problem(path) }
        return value
    }
}
