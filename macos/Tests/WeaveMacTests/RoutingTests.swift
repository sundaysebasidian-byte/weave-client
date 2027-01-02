import Foundation
import Testing
import WeaveCoreBroker
import WeaveCoreRuntime
@testable import WeaveMac

private let repository = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
private let coreURL = repository.appendingPathComponent("macos/Resources/mihomo")
private let assets = repository.appendingPathComponent("app/src/main/assets")

private func provider(_ names: [String], port: Int = 9) -> String {
    "proxies:\n" + names.map { "  - { name: '\($0)', type: http, server: 127.0.0.1, port: \(port) }\n" }.joined()
}

private func catalog() throws -> ServiceCatalog {
    let text = try String(contentsOf: assets.appendingPathComponent("services/catalog.txt"), encoding: .utf8)
    return try #require(ServiceCatalog(text: text))
}

private func temporaryRoot() -> URL {
    FileManager.default.temporaryDirectory.appendingPathComponent("WeaveRouting-\(UUID())")
}

@Suite("Routing with the shipped core", .serialized)
struct RoutingCoreTests {
    @Test func liveReaderSharesTheCoreAndRecoversAfterDormancy() async throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let runtime = try CoreRuntime.prepare(provider: provider(["Alpha"]), selectedNodeName: "Alpha",
                                               plan: RoutingPlan(cnDirect: false), geodata: assets.appendingPathComponent("geodata"),
                                               enableTun: false, root: root)
        #expect(!FileManager.default.fileExists(atPath: runtime.directory.url.appendingPathComponent("GeoSite.dat").path))
        let child = try CoreProcess(executable: coreURL, runtime: runtime, environment: .isolated, onExit: {})
        do {
            try await CoreRuntime.waitUntilReady(runtime: runtime, pid: child.processIdentifier, requireTun: false)
            let api = CoreTelemetry(runtime: runtime)
            async let a = api.traffic()
            async let b = CoreTelemetry(runtime: runtime).traffic()
            let pair = try await (a, b)
            #expect(pair.0 == pair.1)
            let next = try await api.traffic()
            #expect(next.totalDownload >= pair.0.totalDownload)
            try await Task.sleep(for: .milliseconds(1500))
            let sample = try await api.snapshot()
            #expect(sample.upload != nil && sample.download != nil)
            let resumed = try await api.traffic()
            #expect(resumed.totalDownload >= next.totalDownload)
        } catch {
            _ = await child.stop()
            throw error
        }
        #expect(await child.stop())
        #expect(try runtime.directory.removeAfterCoreExit())
    }

    @Test(arguments: [RoutingPlan.Strategy.fastest, .failover, .balance])
    func theCoreAcceptsEveryKindOfRuleWithTheShippedData(strategy: RoutingPlan.Strategy) async throws {
        let catalog = try catalog()
        #expect(Set(catalog.categories.keys) == Set(ServiceKind.allCases))
        let plan = RoutingPlan(
            strategy: strategy, dns: .custom, customDNS: "tls://dns.example.com", cnDirect: true, ipv6: false,
            providers: [provider(["Alpha"])],
            rules: [.init(.app, "/Applications/A, B (1).app", .group(1, node: "Alpha")),
                    .init(.domain, "a.example.com", .direct), .init(.suffix, "example.org", .reject),
                    .init(.keyword, "ads", .reject), .init(.cidr, "10.0.0.0/8", .main),
                    .init(.cidr, "2001:db8::/32", .group(1, node: nil))],
            services: ServiceKind.allCases.map {
                .init(id: $0.rawValue, exit: .main, domains: catalog.categories[$0]!.domains,
                      networks: catalog.categories[$0]!.networks)
            })
        for tun in [false, true] {
            let root = temporaryRoot()
            defer { try? FileManager.default.removeItem(at: root) }
            let runtime = try CoreRuntime.prepare(provider: provider(["Alpha", "Beta"]), selectedNodeName: "Beta",
                plan: plan, geodata: assets.appendingPathComponent("geodata"), enableTun: tun, root: root)
            let check = try CoreProcess(executable: coreURL, runtime: runtime, mode: .checkConfiguration,
                                        environment: .isolated, onExit: {})
            #expect(try await check.waitForExit(timeout: .seconds(30)) == 0)
            #expect(try runtime.directory.removeAfterCoreExit())
        }
    }

    @Test func theCoreAcceptsGroupsChainsRuleSetsAndOverrides() async throws {
        let alpha = RoutingPlan.Member(provider: 1, node: "Alpha"), beta = RoutingPlan.Member(provider: 0, node: "Beta")
        let plan = RoutingPlan(
            cnDirect: true, providers: [provider(["Alpha", "Gamma"])],
            rules: [.init(.port, "8000-9000", .custom(0)), .init(.network, "udp", .custom(1)),
                    .init(.process, "ssh", .custom(2)), .init(.geosite, "netflix", .custom(3)), .init(.geoip, "JP", .direct),
                    .init(.suffix, "example.org", .custom(4), port: "443", transport: "tcp")],
            groups: [.init(kind: .fastest, members: [alpha, beta]), .init(kind: .failover, members: [alpha]),
                     .init(kind: .balance, members: [beta]), .init(kind: .manual, members: [beta, alpha]),
                     .init(kind: .fastest, members: [alpha], hops: [beta, .init(provider: 1, node: "Gamma")])],
            mainGroup: 4,
            ruleSets: [.init(behavior: 0, exit: .custom(0), entries: ["+.example.com", "*.example.net"]),
                       .init(behavior: 1, exit: .reject, entries: ["192.0.2.0/24", "2001:db8::/32"]),
                       .init(behavior: 2, exit: .direct, entries: ["DOMAIN,a.example.com", "DST-PORT,22", "GEOIP,JP,no-resolve"])],
            hosts: [.init("router.weave-fixture.com", "192.0.2.1"), .init("router.weave-fixture.com", "2001:db8::1")],
            dnsPolicy: [.init("+.corp.weave-fixture.com", "tls://dns.example.com")])
        for tun in [false, true] {
            let root = temporaryRoot()
            defer { try? FileManager.default.removeItem(at: root) }
            let runtime = try CoreRuntime.prepare(provider: provider(["Beta"]), selectedNodeName: nil,
                plan: plan, geodata: assets.appendingPathComponent("geodata"), enableTun: tun, root: root)
            let check = try CoreProcess(executable: coreURL, runtime: runtime, mode: .checkConfiguration,
                                        environment: .isolated, onExit: {})
            #expect(try await check.waitForExit(timeout: .seconds(30)) == 0)
            #expect(try runtime.directory.removeAfterCoreExit())
        }
    }

    @Test func theCoreAcceptsAnOverrideWithEverySection() async throws {
        let override = """
        unified-delay: false
        keep-alive-interval: 30
        disable-keep-alive: false
        dns:
          prefer-h3: true
          use-hosts: true
          cache-algorithm: arc
          fake-ip-filter: ['+.console.weave-fixture.com']
          nameserver-policy:
            '+.corp.weave-fixture.com': 'tls://dns.example.com'
        hosts:
          nas.weave-fixture.com: 192.0.2.9
        proxies:
          - {name: Home, type: socks5, server: 127.0.0.1, port: 1080, dialer-proxy: Family}
        proxy-groups:
          - {name: Fast, type: url-test, use: [Other], filter: Alp, proxies: [Home]}
          - {name: Everything, type: select, include-all: true, proxies: [Fast, DIRECT, DEFAULT]}
        rule-providers:
          mine: {type: inline, behavior: domain, payload: ['+.mine.weave-fixture.com']}
        rules:
          - RULE-SET,mine,Fast
          - 'AND,((GEOSITE,netflix),(NETWORK,UDP)),REJECT'
          - 'DOMAIN-REGEX,^a{1,3}\\.weave-fixture\\.com$,Everything'
          - IP-CIDR,192.0.2.0/24,Family,no-resolve
          - MATCH,Fast
        """
        let plan = RoutingPlan(
            cnDirect: true, providers: [provider(["Alpha", "Gamma"])],
            rules: [.init(.app, "/usr/bin/true", .direct), .init(.expression, "(*.weave-fixture.com | api.weave-fixture.org) & tcp & port:443", .reject)],
            groups: [.init(kind: .manual, members: [.init(provider: 0, node: "Beta")])],
            hosts: [.init("nas.weave-fixture.com", "192.0.2.1")],
            policy: [.init(.suffix, "ads.weave-fixture.com", .reject), .init(.process, "com.example$x", .direct),
                     .init(.cidr, "198.51.100.0/24", .main)],
            patch: .init(text: override, groups: [.init("Family", 0)], subscriptions: [.init("Other", 1)]))
        for tun in [false, true] {
            let root = temporaryRoot()
            defer { try? FileManager.default.removeItem(at: root) }
            let runtime = try CoreRuntime.prepare(provider: provider(["Beta"]), selectedNodeName: nil,
                plan: plan, geodata: assets.appendingPathComponent("geodata"), enableTun: tun, root: root)
            let yaml = try String(contentsOf: runtime.directory.url.appendingPathComponent("config.yaml"), encoding: .utf8)
            #expect(yaml.contains("unified-delay: false"))
            #expect(yaml.contains("own-sub-1"))
            let check = try CoreProcess(executable: coreURL, runtime: runtime, mode: .checkConfiguration,
                                        environment: .isolated, onExit: {})
            #expect(try await check.waitForExit(timeout: .seconds(30)) == 0)
            #expect(try runtime.directory.removeAfterCoreExit())
        }
        var missing = plan
        missing.patch?.groups = []
        #expect(throws: (any Error).self) {
            try CoreRuntime.prepare(provider: provider(["Beta"]), selectedNodeName: nil, plan: missing,
                                    geodata: assets.appendingPathComponent("geodata"), enableTun: false, root: temporaryRoot())
        }
    }

    @Test func modulesAndTheOverrideDecideBeforeOtherRules() async throws {
        let upstream = try Upstream()
        defer { upstream.close() }
        let override = "rules:\n  - DOMAIN-SUFFIX,override-fixture.com,REJECT\n  - DOMAIN-SUFFIX,module-fixture.com,DIRECT\n"
        let plan = RoutingPlan(rules: [.init(.suffix, "override-fixture.com", .main)],
                               policy: [.init(.suffix, "module-fixture.com", .reject)],
                               patch: .init(text: override))
        try await withCore(upstream, plan: plan) { port in
            let open = try fetch("http://open.weave-fixture.com/", through: port)
            let overridden = try fetch("http://a.override-fixture.com/", through: port)
            let module = try fetch("http://a.module-fixture.com/", through: port)
            #expect(open == "weave-session-upstream")
            #expect(overridden != "weave-session-upstream")
            #expect(module != "weave-session-upstream")
        }
    }

    @Test func rulesDecideWhereRequestsLeave() async throws {
        let upstream = try Upstream()
        defer { upstream.close() }
        let catalog = RoutingPlan.Service(id: "ai", exit: .reject, domains: ["+.service-fixture.com"])
        try await withCore(upstream, plan: RoutingPlan(cnDirect: true, rules: [.init(.suffix, "blocked-fixture.com", .reject)],
                                                      services: [catalog])) { port in
            let open = try fetch("http://open.weave-fixture.com/", through: port)
            let blocked = try fetch("http://a.blocked-fixture.com/", through: port)
            let service = try fetch("http://a.service-fixture.com/", through: port)
            #expect(open == "weave-session-upstream")
            #expect(blocked != "weave-session-upstream")
            #expect(service != "weave-session-upstream")
            // Reserved names are in the shipped "private" list, so they never reach the node.
            let local = try fetch("http://printer.test/", through: port)
            #expect(local != "weave-session-upstream")
        }
        // The same request is refused once the program asking has its own rule.
        try await withCore(upstream, plan: RoutingPlan(rules: [.init(.app, "/usr/bin/curl", .reject)])) { port in
            let refused = try fetch("http://open.weave-fixture.com/", through: port)
            #expect(refused != "weave-session-upstream")
        }
        try await withCore(upstream, plan: RoutingPlan(mode: .global, rules: [.init(.app, "/usr/bin/curl", .reject)])) { port in
            let global = try fetch("http://open.weave-fixture.com/", through: port)
            #expect(global == "weave-session-upstream")
        }
    }

    private func withCore(_ upstream: Upstream, plan: RoutingPlan, _ body: (UInt16) throws -> Void) async throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let runtime = try CoreRuntime.prepare(provider: provider(["Fixture"], port: upstream.port),
            selectedNodeName: "Fixture", plan: plan, geodata: assets.appendingPathComponent("geodata"),
            enableTun: false, root: root)
        let core = try CoreProcess(executable: coreURL, runtime: runtime, onExit: {})
        do {
            try await CoreRuntime.waitUntilReady(runtime: runtime, pid: core.processIdentifier, requireTun: false)
            try body(runtime.mixedPort)
        } catch {
            _ = await core.stop()
            throw error
        }
        _ = await core.stop()
        // Nothing the core wrote may be left behind with the subscription.
        #expect(try runtime.directory.removeAfterCoreExit())
    }

    private func fetch(_ url: String, through port: UInt16) throws -> String {
        let curl = Process()
        let output = Pipe()
        curl.executableURL = URL(fileURLWithPath: "/usr/bin/curl")
        curl.arguments = ["-s", "--max-time", "5", "--proxy", "http://127.0.0.1:\(port)", url]
        curl.environment = [:]
        curl.standardOutput = output
        try curl.run()
        let data = output.fileHandleForReading.readDataToEndOfFile()
        curl.waitForExit()
        return String(decoding: data, as: UTF8.self)
    }

    /// The loopback HTTP proxy shared with the readiness tests.
    private final class Upstream {
        let root = temporaryRoot()
        private let server = Process()
        private(set) var port = 0

        init() throws {
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
            server.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
            server.arguments = [repository.appendingPathComponent("tests/fixtures/core-readiness/server.py").path, root.path]
            server.standardOutput = FileHandle.nullDevice
            server.standardError = FileHandle.nullDevice
            try server.run()
            for _ in 0..<500 {
                if let data = try? Data(contentsOf: root.appendingPathComponent("ports.json")),
                   let ports = try? JSONDecoder().decode([String: Int].self, from: data), let value = ports["upstream"] {
                    port = value
                    return
                }
                Thread.sleep(forTimeInterval: 0.01)
            }
            close()
            throw WeaveMacError.message("Upstream fixture did not start")
        }

        func close() {
            if server.isRunning { server.terminate(); server.waitForExit() }
            try? FileManager.default.removeItem(at: root)
        }
    }
}

@Suite("Routing choices")
struct RoutingBuilderTests {
    private func subscription(_ name: String) -> MacSubscription {
        MacSubscription(id: UUID(), name: name, source: "", payload: provider([name]), nodeCount: 1, updatedAt: .distantPast)
    }

    @Test func exitsThatNoLongerExistBlockInsteadOfFallingBack() throws {
        let first = subscription("First"), second = subscription("Second")
        var settings = RoutingSettings()
        settings.apps = [AppRule(path: "/Applications/A.app", name: "A", exit: .auto(UUID())),
                         AppRule(path: "/Applications/B.app", name: "B", exit: .node(first.id, "Gone")),
                         AppRule(path: "/Applications/C.app", name: "C", exit: .node(second.id, "Second"))]
        settings.services = ["ai": .auto(second.id)]
        let build = try RoutingBuilder.build(settings, subscriptions: [first, second], selected: first.id,
            nodes: [first.id: ["First"], second.id: ["Second"]], catalog: try catalog())
        #expect(build.plan.rules.map(\.exit) == [.reject, .reject, .group(1, node: "Second")])
        #expect(build.plan.services.map(\.exit) == [.group(1, node: nil)])
        #expect(build.plan.providers.count == 1)
        #expect(build.plan.cnDirect)
        #expect(build.subscriptions == [first.id, second.id])
        #expect(build.coreName("Second", in: second.id) == "1\u{203A}Second")

        settings.mode = .global
        let global = try RoutingBuilder.build(settings, subscriptions: [first, second], selected: first.id,
                                              nodes: [:], catalog: nil)
        #expect(global.plan.rules.isEmpty && global.plan.services.isEmpty && global.plan.providers.isEmpty)
        #expect(!global.plan.cnDirect)
    }

    @Test func groupsAreBuiltFromTheNodesThatStillExist() throws {
        let first = subscription("First"), second = subscription("Second")
        let nodes = [first.id: ["First"], second.id: ["Second"]]
        var settings = RoutingSettings()
        let chained = CustomGroup(name: "Chain", strategy: .failover, members: [.init(subscription: second.id, node: "Second")],
                                  entry: .init(subscription: first.id, node: "First"))
        let gone = CustomGroup(name: "Gone", members: [.init(subscription: first.id, node: "Removed")])
        let words = CustomGroup(name: "Words", filter: .init(subscription: second.id, include: "sec"))
        settings.groups = [chained, gone, words]
        settings.mainGroup = chained.id
        settings.services = ["ai": .group(gone.id)]
        settings.rules = [LocalRule(kind: .suffix, value: "example.com", exit: .group(words.id)),
                          LocalRule(kind: .suffix, value: "old.example.com", exit: .direct, expires: .distantPast)]
        let build = try RoutingBuilder.build(settings, subscriptions: [first, second], selected: first.id,
                                             nodes: nodes, catalog: try catalog())
        #expect(build.plan.mainGroup == 0)
        #expect(build.plan.groups.map(\.kind) == [.failover, .fastest])
        #expect(build.plan.groups[0].hops == [.init(provider: 0, node: "First")])
        #expect(build.plan.groups[0].members == [.init(provider: 1, node: "Second")])
        #expect(build.plan.rules.map(\.exit) == [.custom(1)])
        #expect(build.plan.services.map(\.exit) == [.reject])

        settings.mainGroup = gone.id
        #expect(throws: (any Error).self) {
            try RoutingBuilder.build(settings, subscriptions: [first, second], selected: first.id, nodes: nodes, catalog: try catalog())
        }
    }

    @Test func fixedManualGroupNeverRetargetsWhenItsChoiceDisappears() throws {
        let a = subscription("A"), b = subscription("B")
        let chosen = NodeRef(subscription: a.id, node: "A")
        let other = NodeRef(subscription: b.id, node: "B")
        let all = [a.id: ["A"], b.id: ["B"]]
        let missing = [a.id: [], b.id: ["B"]]
        var group = CustomGroup(name: "Manual", strategy: .manual, members: [other, chosen], selected: chosen)
        #expect(group.resolve(all) == [chosen, other])
        #expect(group.availableMembers(missing) == [other])
        #expect(group.resolve(missing).isEmpty)
        #expect(!group.usable(missing))
        var settings = RoutingSettings()
        settings.groups = [group]
        settings.rules = [LocalRule(kind: .domain, value: "example.com", exit: .group(group.id))]
        let blocked = try RoutingBuilder.build(settings, subscriptions: [a,b], selected: a.id,
            nodes: missing, catalog: nil)
        #expect(blocked.plan.rules.map(\.exit) == [.reject])
        settings.mainGroup = group.id
        #expect(throws: (any Error).self) {
            try RoutingBuilder.build(settings, subscriptions: [a,b], selected: a.id,
                nodes: missing, catalog: nil)
        }
        // Explicit first-available remains a user-authorized choice.
        group.selected = nil
        settings.groups = [group]
        let fallback = try RoutingBuilder.build(settings, subscriptions: [a,b], selected: a.id,
            nodes: missing, catalog: nil)
        #expect(fallback.plan.mainGroup == 0)
        #expect(fallback.plan.groups[0].members == [.init(provider: 1, node: "B")])
        group.selected = chosen
        group.entry = chosen
        #expect(group.resolve(all).isEmpty)
    }

    @Test func filteredManualGroupPinsItsActualChoiceAndRejectsFilterExclusion() {
        let id = UUID()
        let selected = NodeRef(subscription: id, node: "Beta")
        var group = CustomGroup(name: "Filter", strategy: .manual, filter: .init(subscription: id), selected: selected)
        #expect(group.pinnedNodes == [selected])
        #expect(group.resolve([id: ["Alpha", "Beta"]]).first == selected)
        group.filter?.exclude = "beta"
        #expect(group.availableMembers([id: ["Alpha", "Beta"]]).map(\.node) == ["Alpha"])
        #expect(group.resolve([id: ["Alpha", "Beta"]]).isEmpty)
        group.selected = nil
        #expect(group.resolve([id: ["Alpha", "Beta"]]).map(\.node) == ["Alpha"])
    }

    @Test func groupUsabilityIsIdenticalToResolvedMemberExistence() {
        let a = UUID(), b = UUID()
        let alpha = NodeRef(subscription: a, node: "🇯🇵 Alpha")
        let beta = NodeRef(subscription: a, node: "Beta")
        let other = NodeRef(subscription: b, node: "Other")
        let missing = NodeRef(subscription: a, node: "Missing")
        let filters: [CustomGroup.Filter?] = [
            nil, .init(subscription: a),
            .init(subscription: a, include: "alpha", exclude: ""),
            .init(subscription: a, include: "", exclude: "beta"),
            .init(subscription: a, include: "beta", exclude: "beta"),
            .init(subscription: a, include: String(repeating: "x", count: 49), exclude: ""),
            .init(subscription: b, include: "other", exclude: ""),
            .init(subscription: UUID(), include: "", exclude: "")
        ]
        let rosters: [[NodeRef]] = [[], [alpha], [beta, alpha], [alpha, alpha, beta], [other, missing], [missing]]
        let sources: [[UUID: [String]]] = [
            [:], [a: []], [a: [alpha.node]], [b: [other.node]],
            [a: [alpha.node, beta.node], b: [other.node]],
            [a: [beta.node, alpha.node, alpha.node], b: [other.node]]
        ]
        let fixedChoices: [NodeRef?] = [nil, alpha, beta, other, missing]
        let chains: [(NodeRef?, [NodeRef])] = [
            (nil, []), (alpha, []), (alpha, [other]), (other, [other]), (missing, []), (nil, [missing])
        ]
        var checked = 0
        for strategy in CustomGroup.Strategy.allCases {
            for filter in filters {
                for roster in rosters {
                    for (entry, via) in chains {
                        for selected in fixedChoices {
                            let group = CustomGroup(name: "Fixture", strategy: strategy, members: roster,
                                                    filter: filter, entry: entry, via: via, selected: selected)
                            for nodes in sources {
                                let previous = !group.resolve(nodes).isEmpty &&
                                    group.hops.allSatisfy { nodes[$0.subscription]?.contains($0.node) == true }
                                #expect(group.usable(nodes) == previous)
                                checked += 1
                            }
                        }
                    }
                }
            }
        }
        #expect(checked == 34_560)
        print("WEAVE_GROUP_USABILITY_EQUIVALENT cases=\(checked) exact-resolve-oracle")
    }

    @Test func groupUsabilityStopsLabelWorkAtTheFirstMatchWithoutRetargetingManualChoice() {
        let id = UUID(), nameCount = 600
        let names = (0..<nameCount).map { "🇯🇵 Synthetic node \($0)" }
        let nodes = [id: names]
        let last = NodeRef(subscription: id, node: names[nameCount - 1])
        var group = CustomGroup(name: "Fixture", filter: .init(subscription: id, include: "synthetic", exclude: ""))
        var calls = 0
        func label(_ name: String) -> String {
            calls += 1
            return ClashNodeNames.display(name)
        }
        // Old resolve normalizes all 600 labels before capping at 512.
        #expect(group.resolve(nodes).count == RoutingPlan.maxGroupMembers)
        #expect(group.usable(nodes, displayLabel: label))
        #expect(calls == 1)
        let first = calls
        group.strategy = .manual
        group.selected = last
        calls = 0
        // The manual choice is beyond the original cap but resolve moves it
        // first; the existence check must retain that exact identity.
        #expect(group.resolve(nodes).first == last)
        #expect(group.usable(nodes, displayLabel: label))
        #expect(calls == 1)
        let manual = calls
        group.filter?.exclude = "synthetic"
        calls = 0
        #expect(!group.usable(nodes, displayLabel: label))
        #expect(group.resolve(nodes).isEmpty)
        #expect(calls == 1)
        let rejectedFixed = calls
        group.selected = nil
        calls = 0
        #expect(!group.usable(nodes, displayLabel: label))
        #expect(calls == nameCount)
        let none = calls
        group.filter = .init(subscription: id)
        calls = 0
        #expect(group.usable(nodes, displayLabel: label))
        #expect(calls == 0)
        let noWords = calls
        group.entry = NodeRef(subscription: id, node: "Missing")
        calls = 0
        #expect(!group.usable(nodes, displayLabel: label))
        #expect(calls == 0)
        let invalidHop = calls
        group.entry = last
        group.selected = last
        #expect(!group.usable(nodes))
        #expect(group.resolve(nodes).isEmpty)
        print("WEAVE_GROUP_USABILITY_LABEL_WORK names=\(nameCount) first=\(first) fixed=\(manual) rejectedFixed=\(rejectedFixed) noMatch=\(none) noWords=\(noWords) invalidHop=\(invalidHop)")
    }

    @Test func allSavedGroupReferencesAreProtectedEvenWhenDisabled() {
        let group = CustomGroup(name: "G")
        let exit = ExitChoice.group(group.id)
        var settings = RoutingSettings()
        #expect(!settings.groupInUse(group.id))
        settings.mainGroup = group.id
        #expect(settings.groupInUse(group.id))
        settings.mainGroup = nil
        settings.apps = [AppRule(path: "/Applications/A.app", name: "A", exit: exit)]
        #expect(settings.groupInUse(group.id))
        settings.apps = []
        settings.rules = [LocalRule(kind: .domain, value: "example.com", exit: exit, enabled: false)]
        #expect(settings.groupInUse(group.id))
        settings.rules = []
        settings.services["ai"] = exit
        #expect(settings.groupInUse(group.id))
        settings.services = [:]
        settings.ruleSets = [RemoteRuleSet(name: "Saved", url: "https://example.com/rules", behavior: .domain, exit: exit, enabled: false)]
        #expect(settings.groupInUse(group.id))
        settings.ruleSets = []
        #expect(!settings.groupInUse(group.id))
    }

    @Test func clashRulesAndTheRouteCheckAgreeOnOrder() throws {
        let imported = try ClashRules("""
        rules:
          - DOMAIN-SUFFIX,example.com,DIRECT
          - IP-CIDR,192.0.2.0/24,REJECT,no-resolve
          - RULE-SET,ads,REJECT
          - AND,((DOMAIN,a),(DST-PORT,1)),Proxy
          - MATCH,Proxy
        rule-providers:
          ads: { type: http, behavior: domain, url: "https://rules.example.invalid/ads.yaml" }
        """)
        #expect(imported.rules.map(\.kind) == ["suffix", "cidr"])
        #expect(imported.rules.map(\.target) == [.direct, .reject])
        #expect(imported.providers.map(\.url) == ["https://rules.example.invalid/ads.yaml"])
        #expect(imported.skipped == 1)

        var settings = RoutingSettings()
        settings.rules = [LocalRule(kind: .suffix, value: "example.com", exit: .direct),
                          LocalRule(kind: .cidr, value: "192.0.2.0/24", exit: .reject)]
        let set = RemoteRuleSet(name: "Ads", url: "", behavior: .domain, exit: .reject)
        settings.ruleSets = [set]
        func exit(_ host: String) -> ExitChoice? {
            RouteExplanation.explain(host, settings: settings, ruleEntries: [set.id: ["+.example.net", "+.example.com"]],
                                     catalog: nil).exit
        }
        #expect(exit("www.example.com") == .direct)
        #expect(exit("192.0.2.200") == .reject)
        #expect(exit("ads.example.net") == .reject)
        #expect(exit("other.example.org") == nil)
        settings.cnDirect = false
        #expect(exit("other.example.org") == .main)
    }

    @Test func settingsSurviveMissingKeys() throws {
        let decoded = try JSONDecoder().decode(RoutingSettings.self, from: Data("{\"mode\":\"global\"}".utf8))
        #expect(decoded.mode == .global && decoded.cnDirect && decoded.blockSTUN && decoded.apps.isEmpty)
        #expect(LocalRule.problem(.cidr, "10.0.0.0/33") != nil)
        #expect(LocalRule.problem(.cidr, "10.0.0.0/8") == nil)
        #expect(LocalRule.problem(.suffix, "a b") != nil)
    }

    @Test func emptySnapshotStillAccountsForShortLivedTraffic() throws {
        let body = Data(#"{"uploadTotal":42,"downloadTotal":4294967300,"connections":[]}"#.utf8)
        let snapshot = try CoreTelemetry.parseSnapshot(body)
        #expect(snapshot.connections.isEmpty)
        #expect(snapshot.upload == 42)
        #expect(snapshot.download == 4_294_967_300)
    }

    @Test func connectionListIsReadBusiestFirst() throws {
        let body = """
        {"connections":[
          {"id":"a","metadata":{"network":"tcp","host":"small.test","destinationPort":"443"},"upload":1,"download":1,
           "start":"2026-01-02T03:04:05.123456789Z","chains":["node","group"],"rule":"Match"},
          {"id":"b","metadata":{"destinationIP":"192.0.2.1","destinationPort":"80","processPath":"/usr/bin/curl"},
           "upload":10,"download":90,"chains":["DIRECT"],"rule":"GeoIP","rulePayload":"CN"}
        ]}
        """
        let connections = try CoreTelemetry.parseConnections(Data(body.utf8))
        #expect(connections.map(\.id) == ["b", "a"])
        #expect(connections[0].host == "192.0.2.1" && connections[0].exit == "DIRECT")
        #expect(connections[1].port == 443 && connections[1].exit == "node" && connections[1].started > 0)
    }

    @Test func checkResultsAreParsedFromTheServicesReplies() {
        #expect(NetworkCheck.address(from: Data("{\"ip\":\"203.0.113.9\"}".utf8)) == "203.0.113.9")
        #expect(NetworkCheck.address(from: Data("<html>".utf8)) == nil)
        #expect(NetworkCheck.country(fromTrace: "h=x\nloc=JP\n") == "JP")
        #expect(NetworkCheck.isCoreAddress(0xC612_0005))
        #expect(!NetworkCheck.isCoreAddress(0x0808_0808))
    }

    @Test func backupsLeaveOutWhatAndroidWouldRefuse() throws {
        let id = UUID()
        var content = BackupContent()
        content.fromMac = true
        content.subscriptions = [MacSubscription(id: id, name: "One", source: "https://example.com/sub",
                                                 payload: provider(["Alpha", "Beta"]), nodeCount: 2, updatedAt: Date())]
        var chain = CustomGroup(name: "Chain", strategy: .manual, members: [NodeRef(subscription: id, node: "Beta")])
        chain.entry = NodeRef(subscription: id, node: "Alpha")
        content.routing.groups = [chain]
        content.routing.rules = [
            LocalRule(kind: .suffix, value: "cn", exit: .direct),
            LocalRule(kind: .domain, value: "a.example.com", exit: .direct),
            LocalRule(kind: .cidr, value: "192.0.2.1", exit: .reject),
        ]
        let entries = try BackupDocument.entries(content, appVersion: "0.1.0")
        func rows(_ name: String) throws -> [[String: Any]] {
            let data = try #require(entries[name])
            let value = try JSONSerialization.jsonObject(with: data)
            return try #require(value as? [[String: Any]])
        }
        #expect(try rows("local-rules.json").map { $0["value"] as? String } == ["a.example.com", "192.0.2.1/32"])
        #expect(try rows("custom-groups.json").map { $0["strategy"] as? String } == ["FAILOVER"])
        // A Mac reads its own full state, so nothing is lost between Macs.
        let restored = try BackupDocument.read(entries)
        #expect(restored.routing == content.routing)
        #expect(restored.skipped == 0)
    }

    @Test func everyShownChineseStringIsTranslated() throws {
        let sources = repository.appendingPathComponent("macos/Sources/WeaveMac")
        let pattern = try NSRegularExpression(pattern: "\\bL\\(\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        let files = try #require(FileManager.default.enumerator(at: sources, includingPropertiesForKeys: nil))
        var keys: Set<String> = []
        for case let file as URL in files where file.pathExtension == "swift" && file.lastPathComponent != "Translations.swift" {
            let text = try String(contentsOf: file, encoding: .utf8)
            for match in pattern.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
                keys.insert(String(text[Range(match.range(at: 1), in: text)!]))
            }
        }
        keys.formUnion(MacDestination.allCases.map(\.rawValue))
        keys.formUnion(RoutingSettings.Mode.allCases.map(\.title))
        keys.formUnion(RoutingSettings.Strategy.allCases.map(\.title))
        keys.formUnion(LocalRule.Kind.allCases.map(\.title))
        keys.formUnion(ServiceKind.allCases.map(\.title).filter { $0 != "AI" })
        keys.formUnion(WeavePalette.allCases.map(\.title))
        let rows = Localization.rows()
        #expect(keys.filter { rows[$0] == nil }.sorted() == [])
        for (key, row) in rows {
            let placeholders = key.components(separatedBy: "%@").count
            #expect(row.count == Localization.columns.count)
            #expect(row.allSatisfy { !$0.isEmpty && $0.components(separatedBy: "%@").count == placeholders }, "\(key)")
        }
    }
}
