import Foundation
import WeaveCoreBroker
import WeaveCoreRuntime

/// Where the user sends matching traffic. Stored by subscription and node name.
enum ExitChoice: Codable, Hashable, Sendable {
    case main, direct, reject
    case auto(UUID)
    case node(UUID, String)

    var subscriptionID: UUID? {
        switch self {
        case let .auto(id), let .node(id, _): id
        default: nil
        }
    }
}

struct AppRule: Codable, Hashable, Identifiable, Sendable {
    var path: String
    var name: String
    var exit: ExitChoice
    var id: String { path }
}

struct LocalRule: Codable, Hashable, Identifiable, Sendable {
    enum Kind: String, Codable, CaseIterable, Sendable {
        case suffix, domain, keyword, cidr
        var title: String {
            switch self {
            case .suffix: "域名后缀"
            case .domain: "完整域名"
            case .keyword: "关键词"
            case .cidr: "IP 网段"
            }
        }
        var matcher: RoutingPlan.Matcher {
            switch self {
            case .suffix: .suffix
            case .domain: .domain
            case .keyword: .keyword
            case .cidr: .cidr
            }
        }
    }

    var id = UUID()
    var kind: Kind
    var value: String
    var exit: ExitChoice
    var enabled = true

    /// Nil when the value can be handed to the core.
    static func problem(_ kind: Kind, _ value: String) -> String? {
        if kind == .cidr {
            return (try? CoreConfiguration.network(value)) == nil ? L("IP 网段格式应为 地址/前缀") : nil
        }
        return (try? CoreConfiguration.domain(value)) == nil ? L("域名规则只能包含字母、数字、点、短横线和下划线") : nil
    }
}

/// The overseas service categories, in the order they win when lists overlap.
enum ServiceKind: String, Codable, CaseIterable, Identifiable, Sendable {
    case ai, messaging, streaming, social, games, development
    var id: String { rawValue }
    var title: String {
        switch self {
        case .ai: "AI"
        case .messaging: "即时通讯"
        case .streaming: "流媒体"
        case .social: "社交媒体"
        case .games: "游戏"
        case .development: "开发者网站"
        }
    }
    var symbol: String {
        switch self {
        case .ai: "sparkles"
        case .messaging: "bubble.left.and.bubble.right"
        case .streaming: "play.rectangle"
        case .social: "person.2"
        case .games: "gamecontroller"
        case .development: "chevron.left.forwardslash.chevron.right"
        }
    }
}

struct RoutingSettings: Codable, Equatable, Sendable {
    enum Mode: String, Codable, CaseIterable, Sendable {
        case rule, global, direct
        var title: String {
            switch self {
            case .rule: "规则"
            case .global: "全局"
            case .direct: "直连"
            }
        }
    }

    enum Strategy: String, Codable, CaseIterable, Sendable {
        case fastest, failover, balance
        var title: String {
            switch self {
            case .fastest: "最低延迟"
            case .failover: "故障切换"
            case .balance: "负载均衡"
            }
        }
    }

    enum DNS: String, Codable, CaseIterable, Sendable {
        case standard, privacy, alidns, tencent, cloudflare, google, quad9, mullvad, adblock, family, custom
        var title: String {
            switch self {
            case .standard: "默认"
            case .privacy: "国内隐私"
            case .alidns: "阿里 DNS"
            case .tencent: "腾讯 DNS"
            case .cloudflare: "Cloudflare"
            case .google: "Google Public DNS"
            case .quad9: "Quad9 Secure"
            case .mullvad: "Mullvad DNS"
            case .adblock: "屏蔽广告"
            case .family: "家庭过滤"
            case .custom: "自定义"
            }
        }
    }

    var mode = Mode.rule
    var strategy = Strategy.fastest
    var dns = DNS.standard
    var customDNS = ""
    var cnDirect = true
    var blockSTUN = true
    var ipv6 = true
    var apps: [AppRule] = []
    var services: [String: ExitChoice] = [:]
    var rules: [LocalRule] = []

    init() {}

    /// Missing keys keep their defaults, so settings survive new versions.
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        mode = try values.decodeIfPresent(Mode.self, forKey: .mode) ?? .rule
        strategy = try values.decodeIfPresent(Strategy.self, forKey: .strategy) ?? .fastest
        dns = try values.decodeIfPresent(DNS.self, forKey: .dns) ?? .standard
        customDNS = try values.decodeIfPresent(String.self, forKey: .customDNS) ?? ""
        cnDirect = try values.decodeIfPresent(Bool.self, forKey: .cnDirect) ?? true
        blockSTUN = try values.decodeIfPresent(Bool.self, forKey: .blockSTUN) ?? true
        ipv6 = try values.decodeIfPresent(Bool.self, forKey: .ipv6) ?? true
        apps = try values.decodeIfPresent([AppRule].self, forKey: .apps) ?? []
        services = try values.decodeIfPresent([String: ExitChoice].self, forKey: .services) ?? [:]
        rules = try values.decodeIfPresent([LocalRule].self, forKey: .rules) ?? []
    }
}

/// One session's plan, plus how its subscriptions are numbered in the core.
struct RoutingBuild: Sendable {
    var plan: RoutingPlan
    /// Subscription identifiers in provider order; the selected one is first.
    var subscriptions: [UUID]

    /// The name the core knows a node by.
    func coreName(_ node: String, in subscription: UUID) -> String? {
        guard let index = subscriptions.firstIndex(of: subscription) else { return nil }
        return index == 0 ? node : "\(index)\u{203A}\(node)"
    }
}

enum RoutingBuilder {
    static func validDNS(_ value: String) -> Bool { (try? CoreConfiguration.resolver(value)) != nil }

    /// A rule whose exit no longer exists blocks its traffic instead of sending it elsewhere.
    static func build(_ settings: RoutingSettings, subscriptions: [MacSubscription], selected: UUID,
                      nodes: [UUID: [String]], catalog: ServiceCatalog?) throws -> RoutingBuild {
        var order = [selected]
        var payloads: [String] = []
        var bytes = subscriptions.first { $0.id == selected }?.payload.utf8.count ?? 0

        func exit(_ choice: ExitChoice) throws -> RoutingPlan.Exit {
            switch choice {
            case .main: return .main
            case .direct: return .direct
            case .reject: return .reject
            case let .auto(id), let .node(id, _):
                guard let subscription = subscriptions.first(where: { $0.id == id }) else { return .reject }
                var node: String?
                if case let .node(_, name) = choice {
                    guard nodes[id]?.contains(name) == true else { return .reject }
                    node = name
                }
                if !order.contains(id) {
                    bytes += subscription.payload.utf8.count
                    guard order.count < RoutingPlan.maxProviders, bytes <= BrokerMessage.maxProviderBytes else {
                        throw WeaveMacError.message("分流用到的订阅太多或太大，请减少指向其他订阅的规则")
                    }
                    order.append(id)
                    payloads.append(try ClashProviderSanitizer.sanitize(subscription.payload))
                }
                return .group(UInt8(order.firstIndex(of: id)!), node: node)
            }
        }

        var plan = RoutingPlan()
        plan.mode = switch settings.mode {
        case .rule: .rule
        case .global: .global
        case .direct: .direct
        }
        plan.strategy = switch settings.strategy {
        case .fastest: .fastest
        case .failover: .failover
        case .balance: .balance
        }
        plan.dns = switch settings.dns {
        case .standard: .standard
        case .privacy: .privacy
        case .alidns: .alidns
        case .tencent: .tencent
        case .cloudflare: .cloudflare
        case .google: .google
        case .quad9: .quad9
        case .mullvad: .mullvad
        case .adblock: .adblock
        case .family: .family
        case .custom: .custom
        }
        plan.customDNS = settings.dns == .custom ? settings.customDNS.trimmingCharacters(in: .whitespacesAndNewlines) : ""
        if settings.dns == .custom { _ = try CoreConfiguration.resolver(plan.customDNS) }
        plan.blockSTUN = settings.blockSTUN
        plan.ipv6 = settings.ipv6
        plan.cnDirect = settings.cnDirect && settings.mode == .rule
        guard settings.mode == .rule else { return RoutingBuild(plan: plan, subscriptions: order) }

        for app in settings.apps {
            plan.rules.append(.init(.app, app.path, try exit(app.exit)))
        }
        for rule in settings.rules where rule.enabled {
            plan.rules.append(.init(rule.kind.matcher, rule.value, try exit(rule.exit)))
        }
        guard plan.rules.count <= RoutingPlan.maxRules else { throw WeaveMacError.message("分流规则超过上限，请删除一些规则") }
        for kind in ServiceKind.allCases {
            guard let choice = settings.services[kind.rawValue] else { continue }
            guard let entry = catalog?.categories[kind] else { throw WeaveMacError.message("缺少服务分类数据") }
            plan.services.append(.init(id: kind.rawValue, exit: try exit(choice),
                                       domains: entry.domains, networks: entry.networks))
        }
        plan.providers = payloads
        return RoutingBuild(plan: plan, subscriptions: order)
    }
}
