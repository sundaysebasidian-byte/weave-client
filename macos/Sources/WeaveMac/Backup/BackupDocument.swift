import Foundation
import WeaveCoreRuntime
import WeaveImport

/// What a backup holds, in Mac terms.
struct BackupContent: Sendable {
    var createdAt = Date()
    /// Written by a Mac, so app rules and every Mac setting come along.
    var fromMac = false
    var subscriptions: [MacSubscription] = []
    var routing = RoutingSettings()
    var ruleEntries: [UUID: [String]] = [:]
    var palette: WeavePalette?
    var updateHours: Int?
    var selectedSubscription: UUID?
    var selectedNode: String?
    /// Nil when the backup does not hold them, so the current ones stay.
    var configOverride: OverrideSettings?
    var policyPacks: [PolicyPack]?
    /// Entries this platform cannot use.
    var skipped = 0
}

/// What Android's local rule validator accepts; one row it rejects would refuse the whole restore.
private enum AndroidRules {
    static func domain(_ value: String) -> Bool {
        value.lowercased().wholeMatch(of: #/(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}/#) != nil
    }

    static func keyword(_ value: String) -> Bool {
        value.lowercased().wholeMatch(of: #/[a-z0-9][a-z0-9._-]{0,63}/#) != nil
    }

    static func ports(_ value: String) -> Bool {
        value.wholeMatch(of: #/[1-9][0-9]{0,4}(?:-[1-9][0-9]{0,4})?/#) != nil
    }
}

/// The JSON files inside a backup. Android reads its own files; a Mac also writes its full state
/// into the manifest, which Android ignores.
enum BackupDocument {
    private static let manifest = "manifest.json"

    private struct MacState: Codable {
        var subscriptions: [MacSubscription]
        var routing: RoutingSettings
        var ruleEntries: [String: [String]]
        var palette: String?
        var updateHours: Int?
        var selectedSubscription: UUID?
        var selectedNode: String?
        var configOverride: OverrideSettings?
        var policyPacks: [PolicyStore.Row]?
    }

    private struct Manifest: Codable {
        var format = "weave-backup"
        var version = 2
        var createdAt: Int64
        var app: String
        var mac: MacState?
    }

    private struct Ref: Codable, Hashable {
        var s: String
        var n: String
    }

    private struct SubscriptionRow: Codable {
        var id: String
        var name: String
        var source: String
        var payload: String
        var hiddenWords: [String]?
        var userAgent: String?
        var cadence: String?
    }

    private struct RuleRow: Codable {
        var id: String
        var type: String
        var value: String
        var action: String
        var enabled: Bool
        var groupId: String?
    }

    private struct RuleSetRow: Codable {
        var id: String
        var name: String
        var url: String
        var behavior: String
        var action: String
        var enabled: Bool
        var entries: [String]
    }

    private struct GroupRow: Codable {
        var id: String
        var name: String
        var strategy: String
        var members: [Ref]
        var entry: Ref?
        var via: [Ref]?
        var memberFilter: Filter?

        struct Filter: Codable {
            var subscription: String
            var include: String
            var exclude: String
            var `protocol`: String
        }

        func encode(to encoder: Encoder) throws {
            var values = encoder.container(keyedBy: CodingKeys.self)
            try values.encode(id, forKey: .id)
            try values.encode(name, forKey: .name)
            try values.encode(strategy, forKey: .strategy)
            try values.encode(members, forKey: .members)
            // Android requires the key even without an entry.
            try values.encode(entry, forKey: .entry)
            try values.encodeIfPresent(via, forKey: .via)
        }
    }

    private struct Target: Codable {
        var kind: String
        var label: String
        var subscription: String?
        var node: String?
        var group: String?
    }

    private static let paletteNames: [WeavePalette: String] = [
        .system: "MINIMAL_SYSTEM", .light: "MINIMAL_LIGHT", .whiteGreen: "MINIMAL_WHITE_GREEN", .dark: "MINIMAL_DARK",
        .paper: "MINIMAL_PAPER", .sunrise: "IMPRESSION_SUNRISE", .waterLilies: "WATER_LILIES", .poppy: "POPPY_FIELD",
        .twilight: "TWILIGHT_GARDEN",
    ]
    private static let dnsNames: [RoutingSettings.DNS: String] = [
        .privacy: "PRIVACY", .alidns: "ALI_DNS", .tencent: "TENCENT_DNS", .cloudflare: "CLOUDFLARE_DNS",
        .google: "GOOGLE_DNS", .quad9: "QUAD9_DNS", .mullvad: "MULLVAD_DNS", .adblock: "AD_BLOCK",
        .family: "FAMILY", .custom: "CUSTOM",
    ]
    private static let cadences = ["PAUSED": 0, "SIX": 6, "DAILY": 24, "WEEKLY": 168]
    private static let groupStrategies: [CustomGroup.Strategy: String] = [
        .manual: "SELECT", .fastest: "LOWEST_LATENCY", .failover: "FAILOVER", .balance: "LOAD_BALANCE",
    ]

    // MARK: Writing

    static func entries(_ content: BackupContent, appVersion: String) throws -> [String: Data] {
        let settings = content.routing
        var names: [UUID: [String]] = [:]
        var identifiers: [UUID: [String: String]] = [:]
        for subscription in content.subscriptions {
            guard let document = try? ClashProviderDocument(subscription.payload) else { continue }
            names[subscription.id] = document.names
            identifiers[subscription.id] = document.androidNodeIDs()
        }
        func reference(_ value: NodeRef) -> Ref? {
            // Groups name nodes as shown; Android names them as the subscription wrote them.
            let aliases = content.subscriptions.first { $0.id == value.subscription }?.settings.aliases ?? [:]
            let original = aliases.first { $0.value == value.node }?.key ?? value.node
            return identifiers[value.subscription]?[original].map { Ref(s: value.subscription.uuidString.lowercased(), n: $0) }
        }

        var groups: [GroupRow] = []
        for group in settings.groups.prefix(32) {
            let members = group.resolve(names).prefix(128).compactMap(reference)
            guard !members.isEmpty, group.hops.allSatisfy({ reference($0) != nil }) else { continue }
            // Android refuses a whole backup holding a chained manual group. Failover keeps the
            // chosen member, which `resolve` lists first.
            let strategy = group.strategy == .manual && group.entry != nil ? .failover : group.strategy
            groups.append(GroupRow(id: group.id.uuidString.lowercased(), name: String(group.name.prefix(40)),
                                   strategy: groupStrategies[strategy]!, members: Array(members),
                                   entry: group.entry.flatMap(reference),
                                   via: group.via.isEmpty ? nil : group.via.compactMap(reference)))
        }
        let exported = Set(groups.map(\.id))

        /// Android's local rules only follow the default, go direct, block, or use a group.
        func action(_ exit: ExitChoice) -> (String, String?)? {
            switch exit {
            case .main: ("DEFAULT", nil)
            case .direct: ("DIRECT", nil)
            case .reject: ("REJECT", nil)
            case let .group(id): exported.contains(id.uuidString.lowercased()) ? ("REJECT", id.uuidString.lowercased()) : nil
            case .auto, .node: nil
            }
        }
        var rules: [RuleRow] = []
        for rule in settings.rules where rule.expires == nil && rules.count < 256 {
            guard let (name, group) = action(rule.exit) else { continue }
            let type: String, value: String
            if rule.port != nil || rule.transport != nil {
                let port = rule.port ?? "1-65535"
                guard rule.kind == .suffix || rule.kind == .domain, AndroidRules.domain(rule.value), AndroidRules.ports(port) else { continue }
                type = "DOMAIN_SERVICE"
                let transport = rule.transport ?? "tcp+udp"
                value = "\(rule.kind == .suffix ? "+." : "")\(rule.value.lowercased()):\(port)/\(transport)"
            } else {
                switch rule.kind {
                case .domain, .suffix:
                    guard AndroidRules.domain(rule.value) else { continue }
                    type = rule.kind == .domain ? "DOMAIN" : "DOMAIN_SUFFIX"
                    value = rule.value
                case .keyword:
                    guard AndroidRules.keyword(rule.value) else { continue }
                    type = "DOMAIN_KEYWORD"
                    value = rule.value
                case .cidr:
                    let six = rule.value.contains(":")
                    type = six ? "IP_CIDR6" : "IP_CIDR"
                    value = rule.value.contains("/") ? rule.value : rule.value + (six ? "/128" : "/32")
                case .expression:
                    type = "EXPRESSION"
                    value = rule.value
                case .port, .network, .process, .geosite, .geoip: continue
                }
            }
            rules.append(RuleRow(id: rule.id.uuidString.lowercased(), type: type, value: value, action: name,
                                 enabled: rule.enabled, groupId: group))
        }

        let sets = settings.ruleSets.compactMap { set -> RuleSetRow? in
            guard let entries = content.ruleEntries[set.id], !entries.isEmpty else { return nil }
            let name = switch set.exit {
            case .direct: "DIRECT"
            case .reject: "REJECT"
            default: "DEFAULT"
            }
            return RuleSetRow(id: set.id.uuidString.lowercased(), name: set.name, url: set.url,
                              behavior: set.behavior.rawValue.uppercased(), action: name, enabled: set.enabled, entries: entries)
        }

        let rows = content.subscriptions.map { subscription -> SubscriptionRow in
            let options = subscription.settings
            let cadence = options.updateHours.map { hours in
                hours == 0 ? "PAUSED" : hours <= 6 ? "SIX" : hours <= 24 ? "DAILY" : "WEEKLY"
            }
            return SubscriptionRow(id: subscription.id.uuidString.lowercased(), name: subscription.name,
                                   source: subscription.source, payload: subscription.payload,
                                   hiddenWords: options.hiddenWords.isEmpty ? nil : options.hiddenWords,
                                   userAgent: options.userAgent.isEmpty ? nil : options.userAgent, cadence: cadence)
        }

        func target(_ exit: ExitChoice) -> Target? {
            switch exit {
            case .main: return nil
            case .direct: return Target(kind: "DIRECT", label: "直连")
            case .reject: return Target(kind: "BLOCK", label: "阻止")
            case let .auto(id):
                guard names[id] != nil else { return nil }
                return Target(kind: "AUTO", label: "自动选择", subscription: id.uuidString.lowercased())
            case let .node(id, name):
                guard let value = reference(NodeRef(subscription: id, node: name)) else { return nil }
                return Target(kind: "FIXED", label: ClashNodeNames.display(name), subscription: value.s, node: value.n)
            case let .group(id):
                let key = id.uuidString.lowercased()
                guard exported.contains(key) else { return nil }
                return Target(kind: "GROUP", label: settings.groups.first { $0.id == id }?.name ?? "", group: key)
            }
        }
        var android: [String: Any] = [
            "routingMode": settings.mode.rawValue.uppercased(),
            "automaticStrategy": settings.strategy == .fastest ? "LOWEST_LATENCY" : settings.strategy == .failover ? "FAILOVER" : "LOAD_BALANCE",
            "ipv6Mode": settings.ipv6 ? "DUAL_STACK" : "IPV4_ONLY",
            "blockUdpStun": settings.blockSTUN,
            "domesticDirect": settings.cnDirect,
        ]
        if let dns = dnsNames[settings.dns] { android["dnsProfile"] = dns }
        if settings.dns == .custom { android["customDns"] = settings.customDNS }
        if let palette = content.palette.flatMap({ paletteNames[$0] }) { android["palette"] = palette }
        if let hours = content.updateHours { android["autoUpdateHours"] = [0, 6, 12, 24].contains(hours) ? hours : 24 }
        let selected: ExitChoice? = if let group = settings.mainGroup { .group(group) }
            else if let id = content.selectedSubscription {
                content.selectedNode.map { .node(id, $0) } ?? .auto(id)
            } else { nil }
        let encoder = JSONEncoder()
        func object<T: Encodable>(_ value: T) throws -> Any {
            try JSONSerialization.jsonObject(with: encoder.encode(value))
        }
        if let value = selected.flatMap(target) { android["defaultTarget"] = try object(value) }
        var services: [String: Any] = [:]
        for (key, exit) in settings.services {
            if let value = target(exit) { services[key] = try object(value) }
        }
        if !services.isEmpty { android["serviceExits"] = services }

        if let override = content.configOverride, !override.text.isEmpty {
            android["configOverride"] = ["enabled": override.enabled, "text": override.text] as [String: Any]
        }
        let packs = (content.policyPacks ?? []).map(PolicyStore.Row.init)

        let state = MacState(subscriptions: content.subscriptions, routing: settings,
                             ruleEntries: Dictionary(uniqueKeysWithValues: content.ruleEntries.map { ($0.key.uuidString, $0.value) }),
                             palette: content.palette?.rawValue, updateHours: content.updateHours,
                             selectedSubscription: content.selectedSubscription, selectedNode: content.selectedNode,
                             configOverride: content.configOverride, policyPacks: packs)
        let header = Manifest(createdAt: Int64(content.createdAt.timeIntervalSince1970 * 1000), app: appVersion, mac: state)
        encoder.outputFormatting = [.sortedKeys]
        return [
            manifest: try encoder.encode(header),
            "subscriptions.json": try encoder.encode(rows),
            "routes.json": Data("[]".utf8),
            "settings.json": try JSONSerialization.data(withJSONObject: android, options: [.sortedKeys]),
            "local-rules.json": try encoder.encode(rules),
            "rule-sets.json": try encoder.encode(sets),
            "custom-groups.json": try encoder.encode(groups),
            "policy-packs.json": try encoder.encode(packs),
        ]
    }

    // MARK: Reading

    static func read(_ entries: [String: Data]) throws -> BackupContent {
        let invalid = WeaveMacError.message("备份内容格式无效")
        let decoder = JSONDecoder()
        guard let data = entries[manifest], let header = try? decoder.decode(Manifest.self, from: data),
              header.format == "weave-backup", (1...2).contains(header.version) else { throw invalid }
        var content = BackupContent()
        content.createdAt = Date(timeIntervalSince1970: Double(header.createdAt) / 1000)
        if let mac = header.mac {
            content.fromMac = true
            content.subscriptions = try mac.subscriptions.map { value in
                var checked = value
                let document = try ClashProviderDocument(value.payload)
                checked.payload = try document.sanitized()
                checked.nodeCount = document.names.count
                return checked
            }
            content.routing = mac.routing
            content.ruleEntries = Dictionary(mac.ruleEntries.compactMap { key, value in
                UUID(uuidString: key).map { ($0, value) }
            }, uniquingKeysWith: { first, _ in first })
            content.palette = mac.palette.flatMap(WeavePalette.init(rawValue:))
            content.updateHours = mac.updateHours
            content.selectedSubscription = mac.selectedSubscription
            content.selectedNode = mac.selectedNode
            content.configOverride = mac.configOverride
            content.policyPacks = mac.policyPacks.map { rows in
                let packs = rows.compactMap(\.pack)
                content.skipped += rows.count - packs.count
                return packs
            }
            return content
        }
        do { try readAndroid(entries, into: &content) }
        catch let error as WeaveMacError { throw error }
        catch { throw invalid }
        return content
    }

    private static func readAndroid(_ entries: [String: Data], into content: inout BackupContent) throws {
        let decoder = JSONDecoder()
        func rows<T: Decodable>(_ name: String, _ type: T.Type) throws -> [T] {
            guard let data = entries[name] else { throw WeaveMacError.message("备份内容格式无效") }
            return try decoder.decode([T].self, from: data)
        }
        // Android node identifiers, per subscription, back to the names used here.
        var names: [UUID: [String: String]] = [:]
        for row in try rows("subscriptions.json", SubscriptionRow.self) {
            guard let id = UUID(uuidString: row.id) else { throw WeaveMacError.message("备份内容格式无效") }
            var options = SubscriptionOptions()
            options.hiddenWords = row.hiddenWords ?? []
            options.userAgent = row.userAgent.flatMap { SubscriptionOptions.validUserAgent($0) ? $0 : nil } ?? ""
            options.updateHours = row.cadence.flatMap { cadences[$0] }
            let fetched = FetchedSubscription(text: row.payload, source: row.source, suggestedName: row.name)
            guard let imported = try? DirectSubscriptionImporter.read(fetched),
                  let document = try? ClashProviderDocument(imported.payload) else {
                content.skipped += 1
                continue
            }
            names[id] = Dictionary(document.androidNodeIDs().map { ($0.value, $0.key) }, uniquingKeysWith: { first, _ in first })
            content.subscriptions.append(MacSubscription(
                id: id, name: String(row.name.prefix(80)), source: row.source, payload: try document.sanitized(),
                nodeCount: document.names.count, updatedAt: Date(),
                options: options == SubscriptionOptions() ? nil : options))
        }
        func reference(_ value: Ref) -> NodeRef? {
            guard let id = UUID(uuidString: value.s), let name = names[id]?[value.n] else { return nil }
            return NodeRef(subscription: id, node: name)
        }

        var settings = RoutingSettings()
        for row in try rows("custom-groups.json", GroupRow.self) {
            guard let id = UUID(uuidString: row.id),
                  let strategy = groupStrategies.first(where: { $0.value == row.strategy })?.key else {
                content.skipped += 1
                continue
            }
            var group = CustomGroup(id: id, name: row.name, strategy: strategy, members: row.members.compactMap(reference))
            if let filter = row.memberFilter, let subscription = UUID(uuidString: filter.subscription), filter.protocol.isEmpty {
                group.filter = .init(subscription: subscription, include: filter.include, exclude: filter.exclude)
            }
            let hops = [row.entry].compactMap { $0 } + (row.via ?? [])
            // A chain with a missing hop would silently take a different path.
            guard hops.allSatisfy({ reference($0) != nil }), !group.members.isEmpty || group.filter != nil else {
                content.skipped += 1
                continue
            }
            group.entry = row.entry.flatMap(reference)
            group.via = (row.via ?? []).compactMap(reference)
            settings.groups.append(group)
        }
        let groupIDs = Set(settings.groups.map(\.id))

        func exit(_ action: String, group: String?) -> ExitChoice? {
            if let group { return UUID(uuidString: group).flatMap { groupIDs.contains($0) ? .group($0) : nil } }
            return switch action {
            case "DEFAULT": .main
            case "DIRECT": .direct
            case "REJECT": .reject
            default: nil
            }
        }
        for row in try rows("local-rules.json", RuleRow.self) {
            guard let target = exit(row.action, group: row.groupId) else {
                content.skipped += 1
                continue
            }
            var rule = LocalRule(kind: .suffix, value: row.value, exit: target, enabled: row.enabled)
            switch row.type {
            case "DOMAIN": rule.kind = .domain
            case "DOMAIN_SUFFIX": rule.kind = .suffix
            case "DOMAIN_KEYWORD": rule.kind = .keyword
            case "EXPRESSION": rule.kind = .expression
            case "IP_CIDR", "IP_CIDR6": rule.kind = .cidr
            case "DOMAIN_SERVICE":
                let parts = row.value.split(whereSeparator: { $0 == ":" || $0 == "/" }).map(String.init)
                guard parts.count == 3 else {
                    content.skipped += 1
                    continue
                }
                rule.kind = parts[0].hasPrefix("+.") ? .suffix : .domain
                rule.value = parts[0].hasPrefix("+.") ? String(parts[0].dropFirst(2)) : parts[0]
                rule.port = parts[1]
                rule.transport = parts[2] == "tcp+udp" ? nil : parts[2]
            default:
                content.skipped += 1
                continue
            }
            guard LocalRule.problem(rule.kind, rule.value) == nil else {
                content.skipped += 1
                continue
            }
            settings.rules.append(rule)
        }
        for row in try rows("rule-sets.json", RuleSetRow.self) {
            guard let id = UUID(uuidString: row.id), let behavior = RuleSets.Behavior(rawValue: row.behavior.lowercased()),
                  let target = exit(row.action, group: nil), row.url.lowercased().hasPrefix("https://"),
                  let values = try? RuleSets.parse(row.entries.joined(separator: "\n"), behavior: behavior) else {
                content.skipped += 1
                continue
            }
            settings.ruleSets.append(RemoteRuleSet(id: id, name: String(row.name.prefix(80)), url: row.url, behavior: behavior,
                                                   exit: target, enabled: row.enabled, count: values.count))
            content.ruleEntries[id] = values
        }

        guard let data = entries["settings.json"],
              let values = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw WeaveMacError.message("备份内容格式无效")
        }
        if let mode = (values["routingMode"] as? String).flatMap({ RoutingSettings.Mode(rawValue: $0.lowercased()) }) {
            settings.mode = mode
        }
        switch values["automaticStrategy"] as? String {
        case "FAILOVER": settings.strategy = .failover
        case "LOAD_BALANCE": settings.strategy = .balance
        default: settings.strategy = .fastest
        }
        if let dns = (values["dnsProfile"] as? String).flatMap({ name in dnsNames.first { $0.value == name }?.key }) {
            settings.dns = dns
        }
        settings.customDNS = values["customDns"] as? String ?? ""
        if settings.dns == .custom, !RoutingBuilder.validDNS(settings.customDNS) { settings.dns = .standard }
        settings.ipv6 = values["ipv6Mode"] as? String != "IPV4_ONLY"
        settings.blockSTUN = values["blockUdpStun"] as? Bool ?? settings.blockSTUN
        settings.cnDirect = values["domesticDirect"] as? Bool ?? settings.cnDirect
        if let saved = values["configOverride"] as? [String: Any], let text = saved["text"] as? String,
           text.utf16.count <= ConfigOverride.maxBytes {
            content.configOverride = OverrideSettings(enabled: saved["enabled"] as? Bool ?? false, text: text)
        }
        if entries["policy-packs.json"] != nil {
            let saved = try rows("policy-packs.json", PolicyStore.Row.self)
            let packs = saved.compactMap(\.pack)
            content.skipped += saved.count - packs.count
            content.policyPacks = packs
        }
        content.palette = (values["palette"] as? String).flatMap { name in paletteNames.first { $0.value == name }?.key }
        content.updateHours = values["autoUpdateHours"] as? Int

        func target(_ value: Any?) -> ExitChoice? {
            guard let value, let data = try? JSONSerialization.data(withJSONObject: value),
                  let target = try? decoder.decode(Target.self, from: data) else { return nil }
            let id = target.subscription.flatMap(UUID.init(uuidString:))
            switch target.kind {
            case "DIRECT": return .direct
            case "BLOCK": return .reject
            case "AUTO": return id.flatMap { names[$0] == nil ? nil : .auto($0) }
            case "FIXED":
                guard let id, let name = target.node.flatMap({ names[id]?[$0] }) else { return nil }
                return .node(id, name)
            case "GROUP":
                return target.group.flatMap(UUID.init(uuidString:)).flatMap { groupIDs.contains($0) ? .group($0) : nil }
            default: return nil
            }
        }
        switch target(values["defaultTarget"]) {
        case let .group(id)?: settings.mainGroup = id
        case let .auto(id)?: content.selectedSubscription = id
        case let .node(id, name)?:
            content.selectedSubscription = id
            content.selectedNode = name
        default: break
        }
        for (key, value) in values["serviceExits"] as? [String: Any] ?? [:] where ServiceKind(rawValue: key) != nil {
            if let exit = target(value) { settings.services[key] = exit }
            else { content.skipped += 1 }
        }
        // Android routes apps by package name; those do not exist on a Mac.
        if let data = entries["routes.json"],
           let routes = try? JSONSerialization.jsonObject(with: data) as? [Any] {
            content.skipped += routes.count
        }
        content.routing = settings
    }
}
