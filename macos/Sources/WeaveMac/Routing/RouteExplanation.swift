import Darwin
import Foundation
import WeaveImport

/// Which setting decides where a domain or address goes, checked in the core's order.
struct RouteExplanation: Equatable {
    /// Nil when only the core's geo database can tell.
    var exit: ExitChoice?
    var reason: String
    /// An exit named by the configuration override.
    var exitName: String?

    static func explain(_ host: String, settings: RoutingSettings, ruleEntries: [UUID: [String]],
                        catalog: ServiceCatalog?, lists: PolicyLists? = nil, policy: [PolicyPack.Rule] = [],
                        configOverride: ConfigOverride? = nil) -> RouteExplanation {
        let address = bytes(host)
        for rule in policy {
            let value = RoutingBuilder.policyRule(rule).value
            if matches(rule.type.rawValue, value, host: host, address: address) {
                let exit: ExitChoice = rule.action == .direct ? .direct : rule.action == .reject ? .reject
                    : settings.mainGroup.map(ExitChoice.group) ?? .main
                return .init(exit: exit, reason: L("策略包规则 %@", rule.value))
            }
        }
        func blocked() -> RouteExplanation? {
            guard address == nil else { return nil }
            for (wanted, title, domains) in [(settings.blockAdult, "屏蔽成人网站", lists?.adult), (settings.blockAds, "屏蔽广告和跟踪", lists?.ads)]
            where wanted && domains?.contains(where: { domainEntry($0, matches: host) }) == true {
                return .init(exit: .reject, reason: L("内置策略 %@", L(title)))
            }
            return nil
        }
        if settings.mode != .rule, let found = blocked() { return found }
        if settings.mode == .direct { return .init(exit: .direct, reason: L("直连模式")) }
        let main = settings.mainGroup.map(ExitChoice.group) ?? .main
        if settings.mode == .global { return .init(exit: main, reason: L("全局模式")) }
        // Only the override's plain name and address rules can be judged here.
        for rule in configOverride?.rules ?? [] {
            guard matches(rule.type, rule.payload.lowercased(), host: host, address: address) else { continue }
            let reason = L("配置覆写规则 %@", rule.payload)
            return switch rule.exit {
            case "DIRECT": .init(exit: .direct, reason: reason)
            case "REJECT", "REJECT-DROP": .init(exit: .reject, reason: reason)
            case "DEFAULT": .init(exit: main, reason: reason)
            default: .init(exit: nil, reason: reason, exitName: rule.exit)
            }
        }

        for rule in settings.rules where rule.enabled && !rule.isExpired {
            // Rules that also need a port, protocol or program cannot be decided from a name alone.
            guard rule.port == nil, rule.transport == nil else { continue }
            let value = rule.value.lowercased()
            let matched = switch rule.kind {
            case .domain: host == value
            case .suffix: host == value || host.hasSuffix("." + value)
            case .keyword: address == nil && host.contains(value)
            case .cidr: address.map { contains(value, $0) } ?? false
            case .port, .network, .process, .geosite, .geoip: false
            case .expression: expression(value, matches: host)
            }
            if matched { return .init(exit: rule.exit, reason: L("本地规则 %@", rule.value)) }
        }
        if let found = blocked() { return found }
        for set in settings.ruleSets where set.enabled {
            let entries = ruleEntries[set.id] ?? []
            let matched = entries.contains { entry in
                switch set.behavior {
                case .domain: address == nil && domainEntry(entry, matches: host)
                case .ipcidr: address.map { contains(entry, $0) } ?? false
                case .classical: classical(entry, host: host, address: address)
                }
            }
            if matched { return .init(exit: set.exit, reason: L("规则集 %@", set.name)) }
        }
        for kind in ServiceKind.allCases {
            guard let choice = settings.services[kind.rawValue], let category = catalog?.categories[kind] else { continue }
            let matched = if let address {
                category.networks.contains { contains($0, address) }
            } else {
                category.domains.contains { domainEntry($0, matches: host) }
            }
            if matched { return .init(exit: choice, reason: L("海外服务 %@", L(kind.title))) }
        }
        if settings.cnDirect, address == nil, lists?.mainland.contains(where: { domainEntry($0, matches: host) }) == true {
            return .init(exit: .direct, reason: L("内置策略 %@", L("国内智能直连")))
        }
        if settings.cnDirect { return .init(exit: nil, reason: L("国内地址直连，其余走默认出口")) }
        return .init(exit: main, reason: L("没有匹配的规则"))
    }

    /// Conditions on a port or protocol cannot be judged from a name.
    private static func expression(_ value: String, matches host: String) -> Bool {
        guard let expression = RouteExpression(value), !expression.core.contains("DST-PORT"),
              !expression.core.contains("NETWORK,") else { return false }
        return expression.matches(host)
    }

    /// A rule spelled as a policy module or the core spells its type.
    private static func matches(_ type: String, _ value: String, host: String, address: [UInt8]?) -> Bool {
        switch type {
        case "domain", "DOMAIN": host == value
        case "domain_suffix", "DOMAIN-SUFFIX": host == value || host.hasSuffix("." + value)
        case "domain_keyword", "DOMAIN-KEYWORD": address == nil && host.contains(value)
        case "ip_cidr", "ip_cidr6", "IP-CIDR", "IP-CIDR6": address.map { contains(value, $0) } ?? false
        default: false
        }
    }

    private static func domainEntry(_ entry: String, matches host: String) -> Bool {
        if entry.hasPrefix("+.") {
            let name = String(entry.dropFirst(2))
            return host == name || host.hasSuffix("." + name)
        }
        if entry.hasPrefix("*.") {
            let tail = String(entry.dropFirst(1))
            return host.hasSuffix(tail) && !host.dropLast(tail.count).contains(".")
        }
        if entry.hasPrefix(".") { return host.hasSuffix(entry) }
        return host == entry
    }

    private static func classical(_ entry: String, host: String, address: [UInt8]?) -> Bool {
        let parts = entry.split(separator: ",").map(String.init)
        guard parts.count >= 2 else { return false }
        let value = parts[1].lowercased()
        return switch parts[0] {
        case "DOMAIN": host == value
        case "DOMAIN-SUFFIX": host == value || host.hasSuffix("." + value)
        case "DOMAIN-KEYWORD": address == nil && host.contains(value)
        case "IP-CIDR", "IP-CIDR6": address.map { contains(value, $0) } ?? false
        default: false
        }
    }

    /// The raw bytes of an IPv4 or IPv6 address, or nil for a name.
    static func bytes(_ text: String) -> [UInt8]? {
        var v4 = in_addr(), v6 = in6_addr()
        if text.withCString({ inet_pton(AF_INET, $0, &v4) }) == 1 { return withUnsafeBytes(of: &v4) { Array($0) } }
        if text.withCString({ inet_pton(AF_INET6, $0, &v6) }) == 1 { return withUnsafeBytes(of: &v6) { Array($0) } }
        return nil
    }

    static func contains(_ network: String, _ address: [UInt8]) -> Bool {
        let parts = network.split(separator: "/")
        guard parts.count == 2, let base = bytes(String(parts[0])), base.count == address.count,
              let length = Int(parts[1]), length <= base.count * 8 else { return false }
        for index in 0..<base.count {
            let bits = min(8, max(0, length - index * 8))
            let mask = UInt8(truncatingIfNeeded: 0xFF00 >> bits)
            if base[index] & mask != address[index] & mask { return false }
        }
        return true
    }
}
