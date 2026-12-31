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
        curl.waitUntilExit()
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
            if server.isRunning { server.terminate(); server.waitUntilExit() }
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

    @Test func settingsSurviveMissingKeys() throws {
        let decoded = try JSONDecoder().decode(RoutingSettings.self, from: Data("{\"mode\":\"global\"}".utf8))
        #expect(decoded.mode == .global && decoded.cnDirect && decoded.blockSTUN && decoded.apps.isEmpty)
        #expect(LocalRule.problem(.cidr, "10.0.0.0/33") != nil)
        #expect(LocalRule.problem(.cidr, "10.0.0.0/8") == nil)
        #expect(LocalRule.problem(.suffix, "a b") != nil)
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
        #expect(keys.filter { Localization.table[$0] == nil }.sorted() == [])
        for (key, row) in Localization.table {
            let placeholders = key.components(separatedBy: "%@").count
            #expect(row.count == Localization.columns.count)
            #expect(row.allSatisfy { !$0.isEmpty && $0.components(separatedBy: "%@").count == placeholders }, "\(key)")
        }
    }
}
