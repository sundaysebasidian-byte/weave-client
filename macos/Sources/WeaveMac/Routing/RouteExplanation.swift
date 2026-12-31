import Darwin
import Foundation

/// Which setting decides where a domain or address goes, checked in the core's order.
struct RouteExplanation: Equatable {
    /// Nil when only the core's geo database can tell.
    var exit: ExitChoice?
    var reason: String

    static func explain(_ host: String, settings: RoutingSettings, ruleEntries: [UUID: [String]],
                        catalog: ServiceCatalog?) -> RouteExplanation {
        if settings.mode == .direct { return .init(exit: .direct, reason: L("直连模式")) }
        let main = settings.mainGroup.map(ExitChoice.group) ?? .main
        if settings.mode == .global { return .init(exit: main, reason: L("全局模式")) }
        let address = bytes(host)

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
            }
            if matched { return .init(exit: rule.exit, reason: L("本地规则 %@", rule.value)) }
        }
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
        if settings.cnDirect { return .init(exit: nil, reason: L("国内地址直连，其余走默认出口")) }
        return .init(exit: main, reason: L("没有匹配的规则"))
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
