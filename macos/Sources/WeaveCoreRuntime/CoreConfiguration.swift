import Darwin
import Foundation
import WeaveCoreBroker
import WeaveImport
import Yams

/// Turns one session's subscriptions and routing plan into the core's configuration.
/// Every value from the plan is checked here because the root service trusts nothing it receives.
package struct CoreConfiguration {
    /// Separates a subscription's number from a node name that would otherwise collide.
    static let providerMark = "\u{203A}"

    private(set) var document: PreparedProvider
    private(set) var target = ""
    private let plan: RoutingPlan
    private let prefix = UUID().uuidString
    /// A nil strategy is the session's choice; `select` keeps the listed node.
    private var groups: [(name: String, members: [String], kind: RoutingPlan.Group.Kind?)] = []
    private struct Line {
        var condition: String
        var exit: String
        /// `,no-resolve`, or empty.
        var option = ""
        var text: String { "\(condition),\(exit)\(option)" }
        var usesNode: Bool { !["DIRECT", "REJECT", "REJECT-DROP"].contains(exit) }
    }

    private var rules: [Line] = []
    private var ruleProviders: [(name: String, behavior: String, payload: [String])] = []
    /// Node names of each subscription as the user knows them, mapped to the names in the core.
    private var renamed: [[String: String]] = []
    private var order: [[String]] = []
    private(set) var overrides = ConfigOverride()
    /// Names the override defines, mapped to their names in the core.
    private var ownNames: [String: String] = [:]
    private var ownGroups: [Fields] = []
    private var ownProviders: [(name: String, proxies: [Node])] = []
    private var ownRules: [Line] = []

    init(provider: String, selectedNodeName: String?, plan: RoutingPlan) throws {
        self.plan = plan
        if let patch = plan.patch { overrides = try OverrideDocument.read(patch.text) }
        var merged = try ProviderSecurity.prepare(provider)
        renamed = [Dictionary(uniqueKeysWithValues: merged.names.map { ($0, $0) })]
        order = [merged.names]
        var taken = Set(merged.names)
        for (index, payload) in plan.providers.enumerated() {
            var next = try ProviderSecurity.prepare(payload)
            var map: [String: String] = [:]
            var names: [String] = []
            for position in next.names.indices {
                let original = next.names[position]
                var name = "\(index + 1)\(Self.providerMark)\(original)"
                while taken.contains(name) { name += " " }
                taken.insert(name)
                map[original] = name
                names.append(name)
                next.proxies[position]["name"] = Node(name, Tag(.str))
            }
            for position in next.proxies.indices {
                if let dialer = next.proxies[position]["dialer-proxy"]?.string {
                    next.proxies[position]["dialer-proxy"] = Node(map[dialer] ?? dialer, Tag(.str))
                }
            }
            renamed.append(map)
            order.append(names)
            merged.names += names
            merged.proxies += next.proxies
            merged.materials.merge(next.materials) { first, _ in first }
        }
        document = merged
        if let selectedNodeName, renamed[0][selectedNodeName] == nil {
            throw WeaveMacError.message("所选节点已不存在，请重新选择")
        }
        target = try group(provider: 0, node: selectedNodeName)
        try buildCustomGroups()
        if let main = plan.mainGroup { target = customName(main) }
        try applyOverride()
        try buildRules()
    }

    var needsGeodata: Bool {
        plan.cnDirect || overrides.needsGeodata || plan.rules.contains { $0.matcher == .geosite || $0.matcher == .geoip }
    }

    /// An exit as the override spells it.
    private func ownExit(_ name: String) throws -> String {
        if let own = ownNames[name] { return own }
        if name == "DEFAULT" { return target }
        if ConfigOverride.builtIn.contains(name) { return name }
        guard let index = plan.patch?.groups.first(where: { $0.name == name })?.index, Int(index) < plan.groups.count else {
            throw WeaveMacError.message("配置覆写引用的策略组不存在：\(name)")
        }
        return customName(index)
    }

    private func subscription(_ name: String) throws -> Int {
        guard let index = plan.patch?.subscriptions.first(where: { $0.name == name })?.index, Int(index) < order.count else {
            throw WeaveMacError.message("配置覆写引用的订阅不存在：\(name)")
        }
        return Int(index)
    }

    private mutating func applyOverride() throws {
        guard plan.patch != nil else { return }
        var taken = Set(document.names)
        for name in (overrides.proxies + overrides.groups).compactMap({ $0["name"]?.string }) {
            var core = ConfigOverride.own + name
            while taken.contains(core) { core += " " }
            taken.insert(core)
            ownNames[name] = core
        }
        if !overrides.proxies.isEmpty {
            // The same checks as a subscription's nodes. Dialers are resolved here instead, as they
            // may name a group.
            var bare = overrides.proxies
            for index in bare.indices { bare[index]["dialer-proxy"] = nil }
            var prepared = try ProviderSecurity.prepare(ProviderSecurity.serialize(bare.map { OverrideDocument.node(.map($0)) }))
            for index in prepared.proxies.indices {
                let name = prepared.names[index]
                guard let core = ownNames[name] else { throw invalid }
                prepared.proxies[index]["name"] = Node(core, Tag(.str))
                if let dialer = overrides.proxies[index]["dialer-proxy"]?.string {
                    prepared.proxies[index]["dialer-proxy"] = Node(try ownExit(dialer), Tag(.str))
                }
                document.names.append(core)
                document.proxies.append(prepared.proxies[index])
            }
            document.materials.merge(prepared.materials) { first, _ in first }
        }
        var providers = Set<Int>()
        for var group in overrides.groups {
            let name = group["name"]?.string ?? ""
            group["name"] = .string(ownNames[name] ?? name)
            if group["proxies"] != nil {
                group["proxies"] = NodeValue(try ConfigOverride.names(group, "proxies").map { try ownExit($0) })
            }
            var use = try ConfigOverride.names(group, "use").map { try subscription($0) }
            if group["include-all-providers"] == true { use = Array(order.indices) }
            group["include-all-providers"] = nil
            if !use.isEmpty {
                providers.formUnion(use)
                group["use"] = NodeValue(use.map { "own-sub-\($0)" })
            }
            ownGroups.append(group)
        }
        // Subscription nodes under the names the user knows, so `filter` patterns match them.
        var positions: [String: Int] = [:]
        for (index, name) in document.names.enumerated() { positions[name] = index }
        for index in providers.sorted() {
            let originals = Dictionary(uniqueKeysWithValues: renamed[index].map { ($1, $0) })
            let nodes = try order[index].map { core -> Node in
                guard let position = positions[core], let original = originals[core] else { throw invalid }
                var node = document.proxies[position]
                node["name"] = Node(original, Tag(.str))
                return node
            }
            ownProviders.append(("own-sub-\(index)", nodes))
        }
        for provider in overrides.providers {
            ruleProviders.append((ConfigOverride.own + provider.name, provider.behavior.rawValue, provider.payload))
        }
        for rule in overrides.rules {
            let payload = rule.type == "RULE-SET" ? ConfigOverride.own + rule.payload : rule.payload
            let option = rule.option.map { ",\($0)" } ?? ""
            let exit = try ownExit(rule.exit)
            ownRules.append(Line(condition: "\(rule.type),\(payload)", exit: exit, option: option))
        }
    }

    private func policyRules() throws -> [Line] {
        try plan.policy.map { rule -> Line in
            guard [.domain, .suffix, .keyword, .cidr, .process].contains(rule.matcher),
                  rule.port.isEmpty, rule.transport.isEmpty else { throw invalid }
            return switch rule.exit {
            case .main: try Self.line(rule, exit: target)
            case .direct: try Self.line(rule, exit: "DIRECT")
            case .reject: try Self.line(rule, exit: "REJECT")
            default: throw invalid
            }
        }
    }

    private mutating func group(provider: Int, node: String?) throws -> String {
        guard provider < order.count else { throw invalid }
        let name: String
        let members: [String]
        if let node {
            guard let mapped = renamed[provider][node], let index = order[provider].firstIndex(of: mapped) else {
                throw WeaveMacError.message("分流规则指定的节点已不存在，请在分流页重新选择")
            }
            name = "\(prefix).\(provider).node\(index)"
            members = [mapped]
        } else {
            name = "\(prefix).\(provider).auto"
            members = order[provider]
        }
        if !groups.contains(where: { $0.name == name }) { groups.append((name, members, node != nil ? .manual : nil)) }
        return name
    }

    private func customName(_ index: UInt8) -> String { "\(prefix).custom\(index)" }

    private func coreName(_ member: RoutingPlan.Member) throws -> String {
        guard Int(member.provider) < renamed.count, let name = renamed[Int(member.provider)][member.node] else {
            throw WeaveMacError.message("策略组里的节点已不存在，请重新编辑策略组")
        }
        return name
    }

    private mutating func buildCustomGroups() throws {
        var positions: [String: Int] = [:]
        for (index, name) in document.names.enumerated() { positions[name] = index }
        var taken = Set(document.names)
        for (number, custom) in plan.groups.enumerated() {
            var members = try custom.members.map(coreName)
            // A copy of a node that is dialed through the previous one, as chains need their own.
            func copy(_ name: String, through dialer: String) throws -> String {
                guard let position = positions[name] else { throw invalid }
                var copied = "\(name) \u{21E2}\(number + 1)"
                while taken.contains(copied) { copied += " " }
                taken.insert(copied)
                var node = document.proxies[position]
                node["name"] = Node(copied, Tag(.str))
                node["dialer-proxy"] = Node(dialer, Tag(.str))
                document.names.append(copied)
                document.proxies.append(node)
                return copied
            }
            if let first = custom.hops.first {
                var dialer = try coreName(first)
                for hop in custom.hops.dropFirst() { dialer = try copy(coreName(hop), through: dialer) }
                members = try members.map { try copy($0, through: dialer) }
            }
            groups.append((customName(UInt8(number)), members, custom.kind))
        }
    }

    private mutating func destination(_ exit: RoutingPlan.Exit) throws -> String {
        switch exit {
        case .main: target
        case .direct: "DIRECT"
        case .reject: "REJECT"
        case let .group(provider, node): try group(provider: Int(provider), node: node)
        case let .custom(index):
            if Int(index) < plan.groups.count { customName(index) } else { throw invalid }
        }
    }

    private mutating func buildRules() throws {
        if !plan.ipv6 { rules.append(Line(condition: "IP-CIDR6,::/0", exit: "REJECT", option: ",no-resolve")) }
        if plan.blockSTUN {
            // Browsers fall back to TCP through the proxy instead of exposing the direct address.
            rules += [
                "AND,((NETWORK,UDP),(DST-PORT,3478))",
                "AND,((NETWORK,UDP),(DST-PORT,5349))",
                "AND,((NETWORK,UDP),(DST-PORT,19302-19309))",
                "DOMAIN-SUFFIX,stun.l.google.com",
                "DOMAIN-SUFFIX,stun1.l.google.com",
            ].map { Line(condition: $0, exit: "REJECT") }
        }
        switch plan.mode {
        case .direct:
            rules += try policyRules() + blockedLists()
            rules.append(Line(condition: "MATCH", exit: "DIRECT"))
            return
        case .global:
            rules += try policyRules() + blockedLists()
            rules.append(Line(condition: "MATCH", exit: target))
            return
        case .rule:
            break
        }
        // Per-app choices first, then imported modules, then the override, then the other rules.
        for rule in plan.rules where rule.matcher == .app {
            rules.append(try Self.line(rule, exit: try destination(rule.exit)))
        }
        rules += try policyRules()
        rules += ownRules
        for rule in plan.rules where rule.matcher != .app {
            rules.append(try Self.line(rule, exit: try destination(rule.exit)))
        }
        // After the user's own rules, so one of them can let an entry through.
        rules += try blockedLists()
        for (index, set) in plan.ruleSets.enumerated() {
            guard let behavior = [RuleSets.Behavior.domain, .ipcidr, .classical].enumerated().first(where: { $0.offset == Int(set.behavior) })?.element else {
                throw invalid
            }
            let payload = try set.entries.map { try RuleSets.normalize($0, behavior: behavior) }
            ruleProviders.append(("set-\(index)", behavior.rawValue, payload))
            let exit = try destination(set.exit)
            rules.append(Line(condition: "RULE-SET,set-\(index)", exit: exit, option: behavior == .ipcidr ? ",no-resolve" : ""))
        }
        for service in plan.services {
            let name = try list("svc", service)
            let exit = try destination(service.exit)
            if !service.domains.isEmpty {
                ruleProviders.append((name, "domain", try Self.entries(service.domains)))
                rules.append(Line(condition: "RULE-SET,\(name)", exit: exit))
            }
            if !service.networks.isEmpty {
                let payload = try service.networks.map { try Self.network($0).0 }
                ruleProviders.append(("\(name)-ip", "ipcidr", payload))
                rules.append(Line(condition: "RULE-SET,\(name)-ip", exit: exit, option: ",no-resolve"))
            }
        }
        if plan.cnDirect {
            rules += [Line(condition: "GEOSITE,private", exit: "DIRECT"),
                      Line(condition: "GEOIP,LAN", exit: "DIRECT", option: ",no-resolve"),
                      Line(condition: "GEOSITE,cn", exit: "DIRECT")]
            if !plan.mainland.isEmpty {
                ruleProviders.append((Self.mainland, "domain", try Self.entries(plan.mainland)))
                rules.append(Line(condition: "RULE-SET,\(Self.mainland)", exit: "DIRECT"))
            }
            rules.append(Line(condition: "GEOIP,CN", exit: "DIRECT", option: ",no-resolve"))
        }
        rules.append(Line(condition: "MATCH", exit: target))
    }

    /// The domains the bundled mainland category leaves out.
    private static let mainland = "cn-more"

    private mutating func blockedLists() throws -> [Line] {
        try plan.blocked.map { service in
            let name = try list("block", service)
            ruleProviders.append((name, "domain", try Self.entries(service.domains)))
            return Line(condition: "RULE-SET,\(name)", exit: "REJECT")
        }
    }

    private func list(_ kind: String, _ service: RoutingPlan.Service) throws -> String {
        let name = "\(kind)-\(service.id)"
        guard !service.id.isEmpty, service.id.utf8.allSatisfy({ (97...122).contains($0) || $0 == 45 }),
              !ruleProviders.contains(where: { $0.name == name }) else { throw invalid }
        return name
    }

    private static func entries(_ domains: [String]) throws -> [String] {
        try domains.map { $0.hasPrefix("+.") ? "+." + (try domain(String($0.dropFirst(2)))) : try domain($0) }
    }

    /// Looking a program up costs a scan of every socket, so it is off unless a rule names one.
    private var looksUpPrograms: Bool {
        rules.contains { $0.condition.contains("PROCESS-") || $0.condition.contains("UID,") } ||
            ruleProviders.contains { $0.behavior == "classical" && $0.payload.contains { $0.hasPrefix("PROCESS-") } }
    }

    /// Groups that follow the lowest delay, whose choice `ExitQuality` refines.
    var delayGroups: [String: [String]] {
        var result: [String: [String]] = [:]
        for group in groups where strategy(of: group.kind) == .fastest && group.members.count > 1 { result[group.name] = group.members }
        return result
    }

    private func strategy(of kind: RoutingPlan.Group.Kind?) -> RoutingPlan.Group.Kind {
        kind ?? (plan.strategy == .fastest ? .fastest : plan.strategy == .failover ? .failover : .balance)
    }

    private static func line(_ rule: RoutingPlan.Rule, exit: String) throws -> Line {
        let condition: String
        var option = ""
        func token(_ value: String) throws -> String {
            guard RuleSets.validToken(value) else { throw WeaveMacError.message("分流规则无效，请检查后重试") }
            return value
        }
        switch rule.matcher {
        case .app: condition = "PROCESS-PATH-REGEX,\(try appPattern(rule.value))"
        case .domain: condition = "DOMAIN,\(try domain(rule.value))"
        case .suffix: condition = "DOMAIN-SUFFIX,\(try domain(rule.value))"
        case .keyword: condition = "DOMAIN-KEYWORD,\(try domain(rule.value))"
        case .cidr:
            let (network, isV6) = try network(rule.value)
            condition = "\(isV6 ? "IP-CIDR6" : "IP-CIDR"),\(network)"
            option = ",no-resolve"
        case .port: condition = "DST-PORT,\(try ports(rule.value))"
        case .network: condition = "NETWORK,\(try transport(rule.value))"
        case .process:
            // Android package and binary names may carry `$`.
            _ = try token(rule.value.replacingOccurrences(of: "$", with: "_"))
            condition = "PROCESS-NAME,\(rule.value)"
        case .expression:
            guard let expression = RouteExpression(rule.value) else {
                throw WeaveMacError.message("组合规则无效：\(rule.value)")
            }
            condition = expression.core
        case .geosite: condition = "GEOSITE,\(try token(rule.value))"
        case .geoip:
            condition = "GEOIP,\(try token(rule.value))"
            option = ",no-resolve"
        }
        var extra: [String] = []
        if !rule.port.isEmpty { extra.append("(DST-PORT,\(try ports(rule.port)))") }
        if !rule.transport.isEmpty { extra.append("(NETWORK,\(try transport(rule.transport)))") }
        if extra.isEmpty { return Line(condition: condition, exit: exit, option: option) }
        return Line(condition: "AND,((\(condition)\(option)),\(extra.joined(separator: ",")))", exit: exit)
    }

    package static func ports(_ value: String) throws -> String {
        guard RuleSets.validPorts(value) else { throw WeaveMacError.message("端口应为 1-65535 的数字或范围") }
        return value
    }

    package static func transport(_ value: String) throws -> String {
        guard ["tcp", "udp"].contains(value.lowercased()) else { throw WeaveMacError.message("网络协议只能是 tcp 或 udp") }
        return value.uppercased()
    }

    /// A name for fixed hosts and DNS policy, optionally with a leading wildcard.
    package static func overrideDomain(_ value: String) throws -> String {
        let name = value.lowercased()
        if name.hasPrefix("+.") { return "+." + (try domain(String(name.dropFirst(2)))) }
        if name.hasPrefix("*.") { return "*." + (try domain(String(name.dropFirst(2)))) }
        return try domain(name)
    }

    package static func address(_ value: String) throws -> String {
        var ipv4 = in_addr(), ipv6 = in6_addr()
        guard value.withCString({ inet_pton(AF_INET, $0, &ipv4) == 1 || inet_pton(AF_INET6, $0, &ipv6) == 1 }) else {
            throw WeaveMacError.message("Hosts 的地址必须是 IP")
        }
        return value
    }

    private var invalid: WeaveMacError { .message("分流规则无效，请检查后重试") }

    package static func domain(_ value: String) throws -> String {
        let name = value.lowercased()
        guard !name.isEmpty, name.utf8.count <= 253, !name.hasPrefix("."), !name.hasSuffix("."),
              name.utf8.allSatisfy({ (97...122).contains($0) || (48...57).contains($0) || $0 == 45 || $0 == 46 || $0 == 95 }) else {
            throw WeaveMacError.message("域名规则只能包含字母、数字、点、短横线和下划线：\(value)")
        }
        return name
    }

    package static func network(_ value: String) throws -> (String, Bool) {
        let parts = value.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        let failure = WeaveMacError.message("IP 网段格式应为 地址/前缀：\(value)")
        guard parts.count == 1 || parts.count == 2 else { throw failure }
        var ipv4 = in_addr(), ipv6 = in6_addr()
        let isV4 = parts[0].withCString { inet_pton(AF_INET, $0, &ipv4) == 1 }
        let isV6 = !isV4 && parts[0].withCString { inet_pton(AF_INET6, $0, &ipv6) == 1 }
        guard isV4 || isV6 else { throw failure }
        let limit = isV4 ? 32 : 128
        var length = limit
        if parts.count == 2 {
            guard let parsed = Int(parts[1]), (0...limit).contains(parsed), String(parsed) == parts[1] else { throw failure }
            length = parsed
        }
        return ("\(parts[0])/\(length)", isV6)
    }

    /// A network that stays off the tunnel. A very wide one would leave nothing for it to carry.
    package static func exclusion(_ value: String) throws -> String {
        let (network, isV6) = try network(value)
        guard let length = Int(network.split(separator: "/")[1]), length >= (isV6 ? 7 : 8) else {
            throw WeaveMacError.message("排除网段太大，IPv4 前缀至少 8，IPv6 至少 7")
        }
        return network
    }

    /// Matches the program itself or anything inside an application bundle.
    static func appPattern(_ path: String) throws -> String {
        guard path.hasPrefix("/"), path.utf8.count <= 1024, path.count > 1, !path.hasSuffix("/"),
              !path.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains),
              !path.split(separator: "/").contains("..") else {
            throw WeaveMacError.message("应用路径无效，请重新添加应用")
        }
        var pattern = "^"
        for character in path {
            switch character {
            // A comma would end the rule field, so it is written as its code.
            case ",": pattern += "\\x2C"
            case "\\", ".", "+", "*", "?", "(", ")", "[", "]", "{", "}", "^", "$", "|":
                pattern += "\\" + String(character)
            default: pattern.append(character)
            }
        }
        return pattern + "(/|$)"
    }

    private var resolvers: [String] {
        get throws {
            let china = ["https://doh.pub/dns-query", "https://dns.alidns.com/dns-query"]
            switch plan.dns {
            case .standard: return china + ["https://1.1.1.1/dns-query"]
            case .privacy: return china
            case .alidns: return ["https://dns.alidns.com/dns-query"]
            case .tencent: return ["https://doh.pub/dns-query"]
            case .cloudflare: return ["https://1.1.1.1/dns-query", "https://1.0.0.1/dns-query"]
            case .google: return ["https://dns.google/dns-query"]
            case .quad9: return ["https://dns.quad9.net/dns-query"]
            case .mullvad: return ["https://dns.mullvad.net/dns-query"]
            case .adblock: return ["https://dns.adguard-dns.com/dns-query"]
            case .family: return ["https://family.adguard-dns.com/dns-query"]
            case .custom: return [try Self.resolver(plan.customDNS)]
            }
        }
    }

    package static func resolver(_ value: String) throws -> String {
        let failure = WeaveMacError.message("自定义 DNS 需要 https:// 或 tls:// 地址")
        guard value.utf8.count <= 512, let parts = URLComponents(string: value),
              ["https", "tls"].contains(parts.scheme ?? ""), let host = parts.host, !host.isEmpty,
              parts.user == nil, parts.password == nil, parts.fragment == nil,
              value.utf8.allSatisfy({ $0 > 32 && $0 < 127 && $0 != UInt8(ascii: "'") && $0 != UInt8(ascii: "#") }) else {
            throw failure
        }
        return value
    }

    /// The server for one domain. Unlike the main resolver it may be a plain one, for names only a
    /// campus or company server knows; that server has to be an address.
    package static func domainResolver(_ value: String) throws -> String {
        if let encrypted = try? resolver(value) { return encrypted }
        let failure = WeaveMacError.message("DNS 服务器需要 IP，或 https://、tls:// 地址")
        func isAddress(_ text: String) -> Bool { (try? address(text)) != nil }
        var scheme = "udp", rest = value
        if let mark = value.range(of: "://") {
            scheme = value[..<mark.lowerBound].lowercased()
            rest = String(value[mark.upperBound...])
        }
        guard ["udp", "tcp"].contains(scheme) else { throw failure }
        var host = rest, port = ""
        if rest.hasPrefix("["), let end = rest.firstIndex(of: "]") {
            host = String(rest[rest.index(after: rest.startIndex)..<end])
            port = String(rest[rest.index(after: end)...])
            guard host.contains(":") else { throw failure }
        } else if !isAddress(rest), let colon = rest.lastIndex(of: ":") {
            host = String(rest[..<colon])
            port = String(rest[colon...])
            guard !host.contains(":") else { throw failure }
        }
        guard isAddress(host) else { throw failure }
        if !port.isEmpty {
            guard port.hasPrefix(":"), let number = UInt16(port.dropFirst()), number > 0, String(number) == port.dropFirst() else { throw failure }
        }
        return "\(scheme)://\(host.contains(":") ? "[\(host)]" : host)\(port)"
    }

    private static func providers(_ list: [(name: String, proxies: [Node])]) throws -> String {
        let pairs = list.map { provider in
            (Node(provider.name, Tag(.str)), Node([(Node("type", Tag(.str)), Node("inline", Tag(.str))),
                                                   (Node("payload", Tag(.str)), Node(provider.proxies, Tag(.seq), .block))],
                                                  Tag(.map), .block))
        }
        return try Yams.serialize(node: Node([(Node("proxy-providers", Tag(.str)), Node(pairs, Tag(.map), .block))]),
                                  indent: 2, width: -1, allowUnicode: true)
    }

    private static func json(_ value: Any) throws -> String {
        String(decoding: try JSONSerialization.data(withJSONObject: value, options: [.fragmentsAllowed, .withoutEscapingSlashes]), as: UTF8.self)
    }

    func yaml(for runtime: MacRuntime, enableTun: Bool, geodata: Bool) throws -> String {
        var general: [(String, NodeValue)] = [("unified-delay", true), ("tcp-concurrent", true)]
        for (key, value) in overrides.general.pairs {
            if let index = general.firstIndex(where: { $0.0 == key }) { general[index].1 = value }
            else { general.append((key, value)) }
        }
        var yaml = """
        mixed-port: \(runtime.mixedPort)
        external-controller: '127.0.0.1:\(runtime.controllerPort)'
        secret: '\(runtime.secret)'
        allow-lan: false
        mode: rule
        log-level: warning
        ipv6: true
        find-process-mode: \(looksUpPrograms ? "strict" : "off")
        geodata-mode: true
        geo-auto-update: false
        profile:
          store-selected: false
          store-fake-ip: false
        tunnels:
          - network: [tcp]
            address: 127.0.0.1:\(runtime.readinessListenPort)
            target: 127.0.0.1:\(runtime.readinessTargetPort)
            proxy: DIRECT

        """
        for (key, value) in general { yaml += "\(key): \(value.json)\n" }
        if enableTun {
            yaml += """
            tun:
              enable: true
              stack: mixed
              device: \(runtime.tunDevice)
              inet6-address: ['fdfe:dcba:9876::1/126']
              dns-hijack:
                - 'any:53'
              auto-route: true
              auto-detect-interface: true
              strict-route: true
              mtu: 1500

            """
            if !plan.tunExclusions.isEmpty {
                yaml += "  route-exclude-address: \(try Self.json(plan.tunExclusions.map(Self.exclusion)))\n"
            }
        }
        let servers = try Self.json(try resolvers)
        let china = try Self.json(["https://doh.pub/dns-query", "https://dns.alidns.com/dns-query"])
        yaml += """
        dns:
          enable: true
          ipv6: \(plan.ipv6)
          enhanced-mode: fake-ip
          fake-ip-range: 198.18.0.1/16

        """
        let directCN = plan.cnDirect && plan.mode == .rule && geodata
        var filter = ["*.lan", "*.local", "localhost"]
        // Mainland names keep real addresses so the address rules can classify them.
        if directCN { filter.append("geosite:cn") }
        if directCN, !plan.mainland.isEmpty { filter.append("rule-set:\(Self.mainland)") }
        for name in overrides.fakeIPFilter where !filter.contains(name) { filter.append(name) }
        yaml += "  fake-ip-filter: \(try Self.json(filter))\n"
        yaml += "  default-nameserver: ['223.5.5.5', '119.29.29.29']\n"
        yaml += "  nameserver: \(servers)\n"
        yaml += "  proxy-server-nameserver: \(china)\n"
        var policy: [(String, String)] = []
        for item in plan.dnsPolicy {
            policy.append((try Self.overrideDomain(item.domain), try Self.json([try Self.domainResolver(item.value)])))
        }
        // The override wins where both name the same domain.
        for item in overrides.policies {
            policy.removeAll { $0.0 == item.domain }
            policy.append((item.domain, try Self.json(try item.servers.map(Self.resolver))))
        }
        if plan.dns == .family, plan.openYouTube {
            for name in ["+.youtube.com", "+.youtube-nocookie.com", "youtubei.googleapis.com", "youtube.googleapis.com"]
            where !policy.contains(where: { $0.0 == name }) {
                policy.append((name, try Self.json(["https://unfiltered.adguard-dns.com/dns-query"])))
            }
        }
        // The core takes the first match, so the wide mainland lists follow every single domain.
        if directCN {
            if !policy.contains(where: { $0.0 == "geosite:cn" }) { policy.append(("geosite:cn", china)) }
            if !plan.mainland.isEmpty { policy.append(("rule-set:\(Self.mainland)", china)) }
        }
        if !policy.isEmpty {
            yaml += "  nameserver-policy:\n"
            for (name, servers) in policy { yaml += "    \(try Self.json(name)): \(servers)\n" }
        }
        var addresses: [(String, [String])] = []
        for item in plan.hosts {
            let name = try Self.overrideDomain(item.domain), address = try Self.address(item.value)
            if let index = addresses.firstIndex(where: { $0.0 == name }) { addresses[index].1.append(address) }
            else { addresses.append((name, [address])) }
        }
        for item in overrides.hosts {
            addresses.removeAll { $0.0 == item.name }
            addresses.append((item.name, item.addresses))
        }
        var flags = overrides.dnsFlags
        if flags["prefer-h3"] == nil { flags["prefer-h3"] = .bool(plan.preferH3) }
        // Keeps names in use when a page full of one-off names comes through.
        if flags["cache-algorithm"] == nil { flags["cache-algorithm"] = "arc" }
        if !addresses.isEmpty, flags["use-hosts"] == nil { flags["use-hosts"] = true }
        for (key, value) in flags.pairs { yaml += "  \(key): \(value.json)\n" }
        if !addresses.isEmpty {
            yaml += "hosts:\n"
            for (name, list) in addresses { yaml += "  \(try Self.json(name)): \(try Self.json(list))\n" }
        }
        yaml += """
        sniffer:
          enable: true
          force-dns-mapping: true
          parse-pure-ip: true
          override-destination: false
          sniff:
            TLS:
              ports: [443, 8443]
            HTTP:
              ports: [80, 8080-8880]
            QUIC:
              ports: [443, 8443]

        """
        // Inline nodes ensure -t actually constructs each adapter; file providers can defer
        // their parsing until after startup and silently skip invalid nodes.
        yaml += try ProviderSecurity.serialize(document.proxies)
        yaml += "proxy-groups:\n"
        for group in groups {
            yaml += "  - name: '\(group.name)'\n    proxies: \(try Self.json(group.members))\n"
            switch strategy(of: group.kind) {
            case .manual:
                yaml += "    type: select\n"
                continue
            case .fastest: yaml += "    type: url-test\n    tolerance: 80\n"
            case .failover: yaml += "    type: fallback\n"
            case .balance: yaml += "    type: load-balance\n    strategy: consistent-hashing\n"
            }
            yaml += "    url: 'https://www.gstatic.com/generate_204'\n    interval: 300\n    lazy: true\n"
        }
        for group in ownGroups { yaml += "  - \(NodeValue.map(group).json)\n" }
        if !ownProviders.isEmpty {
            yaml += try Self.providers(ownProviders)
        }
        if !ruleProviders.isEmpty {
            yaml += "rule-providers:\n"
            for provider in ruleProviders {
                yaml += "  \(try Self.json(provider.name)):\n    type: inline\n    behavior: \(provider.behavior)\n"
                yaml += "    payload: \(try Self.json(provider.payload))\n"
            }
        }
        yaml += "rules:\n"
        if plan.blockQUIC, rules.contains(where: \.usesNode) {
            // The same rules decide, except that QUIC which would reach a node is refused.
            yaml += "  - \(try Self.json("SUB-RULE,(AND,((NETWORK,UDP),(DST-PORT,443))),quic"))\n"
        }
        for rule in rules { yaml += "  - \(try Self.json(rule.text))\n" }
        if plan.blockQUIC, rules.contains(where: \.usesNode) {
            yaml += "sub-rules:\n  quic:\n"
            for rule in rules {
                var line = rule
                if line.usesNode { line.exit = "REJECT" }
                yaml += "    - \(try Self.json(line.text))\n"
            }
        }
        return yaml
    }
}
