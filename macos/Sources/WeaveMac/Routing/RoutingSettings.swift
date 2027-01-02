import Foundation
import WeaveCoreBroker
import WeaveCoreRuntime
import WeaveImport

/// Where the user sends matching traffic. Stored by subscription and node name.
enum ExitChoice: Codable, Hashable, Sendable {
    case main, direct, reject
    case auto(UUID)
    case node(UUID, String)
    /// One of the user's own groups.
    case group(UUID)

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

struct NodeRef: Codable, Hashable, Sendable {
    var subscription: UUID
    var node: String
}

/// A user-defined exit made of nodes from any subscriptions, chosen one by one or by words.
/// With `entry` set, every member is dialed through it and then through `via` in order.
struct CustomGroup: Codable, Hashable, Identifiable, Sendable {
    enum Strategy: String, Codable, CaseIterable, Sendable {
        case fastest, failover, balance, manual
        var title: String {
            switch self {
            case .fastest: "最低延迟"
            case .failover: "故障切换"
            case .balance: "负载均衡"
            case .manual: "手动选择"
            }
        }
    }

    struct Filter: Codable, Hashable, Sendable {
        var subscription: UUID
        /// Comma separated; a node matches when it contains any included and no excluded word.
        var include = ""
        var exclude = ""
    }

    var id = UUID()
    var name: String
    var strategy = Strategy.fastest
    var members: [NodeRef] = []
    var filter: Filter?
    var entry: NodeRef?
    var via: [NodeRef] = []
    /// The member a manual group uses.
    var selected: NodeRef?

    static let maxVia = 4

    var hops: [NodeRef] { entry.map { [$0] + via } ?? [] }

    /// Candidates from the authored roster or filter, independent of a fixed manual choice.
    func availableMembers(_ nodes: [UUID: [String]]) -> [NodeRef] {
        var found: [NodeRef]
        if let filter {
            let include = NodeFilter.words(filter.include) ?? [], exclude = NodeFilter.words(filter.exclude) ?? []
            found = (nodes[filter.subscription] ?? [])
                .filter { name in
                    let label = ClashNodeNames.display(name)
                    return (include.isEmpty || NodeFilter.hides(label, words: include)) && !NodeFilter.hides(label, words: exclude)
                }
                .map { NodeRef(subscription: filter.subscription, node: $0) }
        } else {
            found = members.filter { nodes[$0.subscription]?.contains($0.node) == true }
        }
        found.removeAll { hops.contains($0) }
        return found
    }

    /// The members the group can actually use. A fixed selection must never silently retarget.
    /// Nil is the explicit "first available" policy selected in the editor.
    func resolve(_ nodes: [UUID: [String]]) -> [NodeRef] {
        var found = availableMembers(nodes)
        if strategy == .manual, let selected {
            guard let index = found.firstIndex(of: selected) else { return [] }
            found.insert(found.remove(at: index), at: 0)
        }
        return Array(found.prefix(RoutingPlan.maxGroupMembers))
    }

    /// Include a fixed filtered node in refresh protection, even though it is not in members.
    var pinnedNodes: [NodeRef] {
        members + hops + (strategy == .manual ? selected.map { [$0] } ?? [] : [])
    }

    /// Readiness only needs one permitted member and every required hop.
    /// Actual routing still uses resolve(_:), preserving its order and cap.
    func usable(_ nodes: [UUID: [String]]) -> Bool {
        usable(nodes, displayLabel: ClashNodeNames.display)
    }

    // Internal label projection parameter makes the real short-circuit work
    // observable in native tests without timing noise or extra caches.
    func usable(_ nodes: [UUID: [String]], displayLabel: (String) -> String) -> Bool {
        let chain = hops
        guard chain.allSatisfy({ nodes[$0.subscription]?.contains($0.node) == true }) else { return false }
        let fixed = strategy == .manual ? selected : nil
        if let filter {
            guard let names = nodes[filter.subscription] else { return false }
            let include = NodeFilter.words(filter.include) ?? [], exclude = NodeFilter.words(filter.exclude) ?? []
            func admitted(_ name: String) -> Bool {
                // With no filter words, availableMembers() accepts the label
                // regardless of its display normalization.
                if include.isEmpty && exclude.isEmpty { return true }
                let label = displayLabel(name)
                return (include.isEmpty || NodeFilter.hides(label, words: include)) && !NodeFilter.hides(label, words: exclude)
            }
            if let fixed {
                return fixed.subscription == filter.subscription && !chain.contains(fixed)
                    && names.contains(fixed.node) && admitted(fixed.node)
            }
            return names.contains { name in
                !chain.contains(NodeRef(subscription: filter.subscription, node: name)) && admitted(name)
            }
        }
        if let fixed {
            return !chain.contains(fixed) && members.contains(fixed)
                && nodes[fixed.subscription]?.contains(fixed.node) == true
        }
        return members.contains { member in
            !chain.contains(member) && nodes[member.subscription]?.contains(member.node) == true
        }
    }
}

/// A fixed address for a name, or the DNS server used for it.
struct DomainOverride: Codable, Hashable, Identifiable, Sendable {
    var id = UUID()
    var domain: String
    var value: String
}

/// A rule list downloaded from an HTTPS address. Its entries are cached by `RuleSetStore`.
struct RemoteRuleSet: Codable, Hashable, Identifiable, Sendable {
    var id = UUID()
    var name: String
    var url: String
    var behavior: RuleSets.Behavior
    var exit: ExitChoice
    var enabled = true
    var count = 0
    var updatedAt: Date?

    static func title(_ behavior: RuleSets.Behavior) -> String {
        switch behavior {
        case .domain: "域名列表"
        case .ipcidr: "IP 网段列表"
        case .classical: "经典规则"
        }
    }
}

struct LocalRule: Codable, Hashable, Identifiable, Sendable {
    enum Kind: String, Codable, CaseIterable, Sendable {
        case suffix, domain, keyword, cidr, port, network, process, geosite, geoip, expression
        var title: String {
            switch self {
            case .suffix: "域名后缀"
            case .domain: "完整域名"
            case .keyword: "关键词"
            case .cidr: "IP 网段"
            case .port: "端口"
            case .network: "网络协议"
            case .process: "进程名"
            case .geosite: "GeoSite 分类"
            case .geoip: "GeoIP 国家"
            case .expression: "组合规则"
            }
        }
        var matcher: RoutingPlan.Matcher {
            switch self {
            case .suffix: .suffix
            case .domain: .domain
            case .keyword: .keyword
            case .cidr: .cidr
            case .port: .port
            case .network: .network
            case .process: .process
            case .geosite: .geosite
            case .geoip: .geoip
            case .expression: .expression
            }
        }
    }

    var id = UUID()
    var kind: Kind
    var value: String
    var exit: ExitChoice
    var enabled = true
    /// Extra conditions, as Android's domain service rules; nil matches any.
    var port: String?
    var transport: String?
    /// A temporary rule stops applying at this time.
    var expires: Date?

    var isExpired: Bool { expires.map { $0 <= Date() } == true }

    static func portProblem(_ value: String) -> String? {
        RuleSets.validPorts(value) ? nil : L("端口应为 1-65535 的数字或范围")
    }

    /// Nil when the value can be handed to the core.
    static func problem(_ kind: Kind, _ value: String) -> String? {
        switch kind {
        case .cidr:
            return (try? CoreConfiguration.network(value)) == nil ? L("IP 网段格式应为 地址/前缀") : nil
        case .port:
            return portProblem(value)
        case .network:
            return (try? CoreConfiguration.transport(value)) == nil ? L("网络协议只能是 tcp 或 udp") : nil
        case .process, .geosite, .geoip:
            return RuleSets.validToken(value) ? nil : L("只能包含字母、数字和 . _ - ! @ +")
        case .suffix, .domain, .keyword:
            return (try? CoreConfiguration.domain(value)) == nil ? L("域名规则只能包含字母、数字、点、短横线和下划线") : nil
        case .expression:
            return RouteExpression(value.lowercased()) == nil ? L("组合规则无法识别，请检查域名、括号和 | & ! 的写法") : nil
        }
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
    /// Refuses QUIC that would go through a node, so browsers use TCP there.
    var blockQUIC = false
    var preferH3 = true
    /// The family filter also puts YouTube in its restricted mode; off leaves YouTube out of it.
    var restrictYouTube = true
    var blockAds = false
    var blockAdult = false
    /// The local proxy port; nil takes a free one each time.
    var fixedPort: UInt16?
    /// Networks that stay off the tunnel, as `address/prefix`.
    var tunExclusions: [String] = []
    var apps: [AppRule] = []
    var services: [String: ExitChoice] = [:]
    var rules: [LocalRule] = []
    var groups: [CustomGroup] = []
    /// The custom group used as the default exit instead of the selected subscription.
    var mainGroup: UUID?
    var ruleSets: [RemoteRuleSet] = []
    var hosts: [DomainOverride] = []
    var dnsRules: [DomainOverride] = []

    /// A disabled rule still owns its saved exit reference. Explicitly edit all references
    /// before removing a group, instead of silently falling back to the subscription.
    func groupInUse(_ id: UUID) -> Bool {
        let exit = ExitChoice.group(id)
        return mainGroup == id || apps.contains { $0.exit == exit } ||
            rules.contains { $0.exit == exit } || services.values.contains(exit) ||
            ruleSets.contains { $0.exit == exit }
    }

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
        blockQUIC = try values.decodeIfPresent(Bool.self, forKey: .blockQUIC) ?? false
        preferH3 = try values.decodeIfPresent(Bool.self, forKey: .preferH3) ?? true
        restrictYouTube = try values.decodeIfPresent(Bool.self, forKey: .restrictYouTube) ?? true
        blockAds = try values.decodeIfPresent(Bool.self, forKey: .blockAds) ?? false
        blockAdult = try values.decodeIfPresent(Bool.self, forKey: .blockAdult) ?? false
        fixedPort = try values.decodeIfPresent(UInt16.self, forKey: .fixedPort)
        tunExclusions = try values.decodeIfPresent([String].self, forKey: .tunExclusions) ?? []
        apps = try values.decodeIfPresent([AppRule].self, forKey: .apps) ?? []
        services = try values.decodeIfPresent([String: ExitChoice].self, forKey: .services) ?? [:]
        rules = try values.decodeIfPresent([LocalRule].self, forKey: .rules) ?? []
        groups = try values.decodeIfPresent([CustomGroup].self, forKey: .groups) ?? []
        mainGroup = try values.decodeIfPresent(UUID.self, forKey: .mainGroup)
        ruleSets = try values.decodeIfPresent([RemoteRuleSet].self, forKey: .ruleSets) ?? []
        hosts = try values.decodeIfPresent([DomainOverride].self, forKey: .hosts) ?? []
        dnsRules = try values.decodeIfPresent([DomainOverride].self, forKey: .dnsRules) ?? []
    }
}

/// One session's plan, plus how its subscriptions are numbered in the core.
struct RoutingBuild: Sendable {
    var plan: RoutingPlan
    /// Subscription identifiers in provider order; the selected one is first.
    var subscriptions: [UUID]

    /// What a running session is asked about later. The lists a plan carries to the core, tens of
    /// thousands of names with remote rule sets, are of no use here once the core has them.
    var retained: RoutingBuild {
        var build = self
        build.plan.providers = []
        build.plan.services = []
        build.plan.ruleSets = []
        build.plan.policy = []
        build.plan.blocked = []
        build.plan.mainland = []
        build.plan.patch = nil
        return build
    }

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
                      nodes: [UUID: [String]], catalog: ServiceCatalog?, lists: PolicyLists? = nil,
                      ruleEntries: [UUID: [String]] = [:], configOverride: String? = nil,
                      policy: [PolicyPack.Rule] = []) throws -> RoutingBuild {
        var order = [selected]
        var payloads: [String] = []
        var bytes = subscriptions.first { $0.id == selected }?.content.utf8Count ?? 0
        var groups: [RoutingPlan.Group] = []
        var groupIndex: [UUID: UInt8] = [:]

        /// Adds a subscription's nodes to the session when it is first used.
        func provider(_ id: UUID) throws -> UInt8? {
            guard let subscription = subscriptions.first(where: { $0.id == id }) else { return nil }
            if !order.contains(id) {
                bytes += subscription.content.utf8Count
                guard order.count < RoutingPlan.maxProviders, bytes <= BrokerMessage.maxProviderBytes else {
                    throw WeaveMacError.message("分流用到的订阅太多或太大，请减少指向其他订阅的规则")
                }
                order.append(id)
                payloads.append(try ClashProviderSanitizer.sanitize(subscription.payload))
            }
            return UInt8(order.firstIndex(of: id)!)
        }

        /// Nil when the group is gone or has no usable member.
        func group(_ id: UUID) throws -> UInt8? {
            if let index = groupIndex[id] { return index }
            guard let custom = settings.groups.first(where: { $0.id == id }),
                  custom.hops.allSatisfy({ nodes[$0.subscription]?.contains($0.node) == true }) else { return nil }
            let chosen = custom.resolve(nodes)
            guard !chosen.isEmpty else { return nil }
            func member(_ reference: NodeRef) throws -> RoutingPlan.Member {
                guard let index = try provider(reference.subscription) else {
                    throw WeaveMacError.message("策略组里的节点已不存在，请重新编辑策略组")
                }
                return RoutingPlan.Member(provider: index, node: reference.node)
            }
            guard groups.count < RoutingPlan.maxGroups else { throw WeaveMacError.message("用到的策略组超过上限") }
            let kind: RoutingPlan.Group.Kind = switch custom.strategy {
            case .manual: .manual
            case .fastest: .fastest
            case .failover: .failover
            case .balance: .balance
            }
            groups.append(.init(kind: kind, members: try chosen.map(member), hops: try custom.hops.map(member)))
            groupIndex[id] = UInt8(groups.count - 1)
            return UInt8(groups.count - 1)
        }

        func exit(_ choice: ExitChoice) throws -> RoutingPlan.Exit {
            switch choice {
            case .main: return .main
            case .direct: return .direct
            case .reject: return .reject
            case let .group(id): return try group(id).map { .custom($0) } ?? .reject
            case let .auto(id), let .node(id, _):
                guard subscriptions.contains(where: { $0.id == id }) else { return .reject }
                var node: String?
                if case let .node(_, name) = choice {
                    guard nodes[id]?.contains(name) == true else { return .reject }
                    node = name
                }
                guard let index = try provider(id) else { return .reject }
                return .group(index, node: node)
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
        if plan.cnDirect { plan.mainland = lists?.mainland ?? [] }
        for (wanted, id, domains) in [(settings.blockAdult, "adult", lists?.adult), (settings.blockAds, "ads", lists?.ads)] where wanted {
            guard let domains else { throw WeaveMacError.message("缺少服务分类数据") }
            plan.blocked.append(.init(id: id, exit: .reject, domains: domains, networks: []))
        }
        plan.blockQUIC = settings.blockQUIC
        plan.preferH3 = settings.preferH3
        plan.openYouTube = settings.dns == .family && !settings.restrictYouTube
        plan.mixedPort = settings.fixedPort ?? 0
        plan.tunExclusions = try settings.tunExclusions.map(CoreConfiguration.exclusion)
        for item in settings.hosts {
            plan.hosts.append(.init(try CoreConfiguration.overrideDomain(item.domain), try CoreConfiguration.address(item.value)))
        }
        for item in settings.dnsRules {
            plan.dnsPolicy.append(.init(try CoreConfiguration.overrideDomain(item.domain), try CoreConfiguration.domainResolver(item.value)))
        }
        if let mainGroup = settings.mainGroup, settings.mode != .direct {
            guard let index = try group(mainGroup) else { throw WeaveMacError.message("默认出口的策略组没有可用节点，请重新选择") }
            plan.mainGroup = index
        }
        // Policy modules and the override apply in every mode, as on Android.
        guard policy.count <= RoutingPlan.maxPolicyRules else { throw WeaveMacError.message("启用的策略包规则太多，请停用一些") }
        plan.policy = policy.map(Self.policyRule)
        if let configOverride {
            let parsed = try OverrideDocument.read(configOverride)
            var patch = RoutingPlan.Patch(text: configOverride)
            for name in parsed.outerGroups {
                guard let custom = settings.groups.first(where: { $0.name == name }), let index = try group(custom.id) else {
                    throw WeaveMacError.message(L("配置覆写引用的策略组不存在：%@", name))
                }
                patch.groups.append(.init(name, index))
            }
            if parsed.usesAllSubscriptions {
                for subscription in subscriptions { _ = try provider(subscription.id) }
            }
            for name in parsed.usedSubscriptions {
                guard let subscription = subscriptions.first(where: { $0.name == name }),
                      let index = try provider(subscription.id) else {
                    throw WeaveMacError.message(L("配置覆写引用的订阅不存在：%@", name))
                }
                patch.subscriptions.append(.init(name, index))
            }
            plan.patch = patch
        }
        guard settings.mode == .rule else {
            plan.groups = groups
            plan.providers = payloads
            return RoutingBuild(plan: plan, subscriptions: order)
        }

        for app in settings.apps {
            plan.rules.append(.init(.app, app.path, try exit(app.exit)))
        }
        for rule in settings.rules where rule.enabled && !rule.isExpired {
            plan.rules.append(.init(rule.kind.matcher, rule.value, try exit(rule.exit),
                                    port: rule.port ?? "", transport: rule.transport ?? ""))
        }
        guard plan.rules.count <= RoutingPlan.maxRules else { throw WeaveMacError.message("分流规则超过上限，请删除一些规则") }
        var listed = 0
        for set in settings.ruleSets where set.enabled {
            guard let entries = ruleEntries[set.id], !entries.isEmpty else {
                throw WeaveMacError.message("远程规则集还没有下载，请更新或停用它：\(set.name)")
            }
            listed += entries.count
            guard plan.ruleSets.count < RoutingPlan.maxRuleSets, listed <= RoutingPlan.maxRuleSetEntries else {
                throw WeaveMacError.message("启用的远程规则集太大，请停用一些")
            }
            let behavior: UInt8 = set.behavior == .domain ? 0 : set.behavior == .ipcidr ? 1 : 2
            plan.ruleSets.append(.init(behavior: behavior, exit: try exit(set.exit), entries: entries))
        }
        for kind in ServiceKind.allCases {
            guard let choice = settings.services[kind.rawValue] else { continue }
            guard let entry = catalog?.categories[kind] else { throw WeaveMacError.message("缺少服务分类数据") }
            plan.services.append(.init(id: kind.rawValue, exit: try exit(choice),
                                       domains: entry.domains, networks: entry.networks))
        }
        plan.groups = groups
        plan.providers = payloads
        return RoutingBuild(plan: plan, subscriptions: order)
    }

    static func policyRule(_ rule: PolicyPack.Rule) -> RoutingPlan.Rule {
        let matcher: RoutingPlan.Matcher = switch rule.type {
        case .domain: .domain
        case .domainSuffix: .suffix
        case .domainKeyword: .keyword
        case .ipCIDR, .ipCIDR6: .cidr
        case .processName: .process
        }
        var value = rule.value
        if matcher == .domain || matcher == .suffix || matcher == .keyword {
            value = value.lowercased()
            if value.hasPrefix(".") { value.removeFirst() }
        }
        let exit: RoutingPlan.Exit = switch rule.action {
        case .default: .main
        case .direct: .direct
        case .reject: .reject
        }
        return .init(matcher, value, exit)
    }
}
