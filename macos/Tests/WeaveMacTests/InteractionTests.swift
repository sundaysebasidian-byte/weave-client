import CryptoKit
import Foundation
import Testing
import WeaveCoreBroker
import WeaveCoreRuntime
@testable import WeaveMac

@Suite("What stays in memory") struct PackedTextTests {
    @Test func textComesBackByteForByteAndLargeTextIsHeldSmall() {
        let long = (0..<3000).map { "  - {name: '香港 \($0)', type: ss, server: node-\($0).example.invalid, port: 443}" }.joined(separator: "\n")
        for text in ["", "short", "e\u{301}", long] {
            let packed = PackedText(text)
            #expect(packed.text.utf8.elementsEqual(text.utf8))
            #expect(packed.utf8Count == text.utf8.count)
        }
        #expect(PackedText(long) == PackedText(long))
        // The same letter in two spellings: equal as String, and two different passwords to a server.
        #expect("e\u{301}" == "\u{e9}")
        #expect(PackedText("e\u{301}") != PackedText("\u{e9}"))
    }

    @Test func theLibraryFileKeepsItsFormat() throws {
        struct Written: Codable { var id: UUID; var name: String; var source: String; var payload: String; var nodeCount: Int; var updatedAt: Date; var previous: String? }
        let older = Written(id: UUID(), name: "A", source: "https://example.invalid", payload: "proxies: []", nodeCount: 2,
                            updatedAt: Date(timeIntervalSinceReferenceDate: 7), previous: "before")
        var value = try JSONDecoder().decode(MacSubscription.self, from: JSONEncoder().encode(older))
        #expect(value.payload == "proxies: []" && value.previous == "before" && value.canGoBack)
        value.replaceContent("after", nodeCount: 3)
        let again = try JSONDecoder().decode(Written.self, from: JSONEncoder().encode(value))
        #expect(again.payload == "after" && again.previous == "proxies: []" && again.nodeCount == 3)
        value.previous = nil
        let text = String(decoding: try JSONEncoder().encode(value), as: UTF8.self)
        #expect(!text.contains("previous") && !value.canGoBack)
    }

    @Test func aRunningSessionKeepsNoCopyOfTheListsItSent() {
        var plan = RoutingPlan(rules: [.init(.suffix, "example.com", .direct)])
        plan.ruleSets = [.init(behavior: 0, exit: .main, entries: ["a.example"])]
        plan.services = [.init(id: "ai", exit: .main, domains: ["b.example"])]
        plan.blocked = [.init(id: "ads", exit: .reject, domains: ["c.example"])]
        plan.mainland = ["d.example"]
        plan.providers = ["proxies: []"]
        plan.policy = [.init(.domain, "e.example", .reject)]
        plan.patch = .init(text: "rules: []")
        plan.mixedPort = 7890
        plan.killSwitch = true
        plan.tunExclusions = ["10.0.0.0/8"]
        let id = UUID()
        let kept = RoutingBuild(plan: plan, subscriptions: [id]).retained
        #expect(kept.subscriptions == [id] && kept.coreName("x", in: id) == "x")
        #expect(plan.canReplace(kept.plan) && kept.plan.canReplace(plan))
        #expect(kept.plan.rules == plan.rules)
        #expect(kept.plan.ruleSets.isEmpty && kept.plan.services.isEmpty && kept.plan.blocked.isEmpty && kept.plan.mainland.isEmpty)
        #expect(kept.plan.providers.isEmpty && kept.plan.policy.isEmpty && kept.plan.patch == nil)
    }
}

@Suite("Interaction", .serialized) @MainActor struct InteractionTests {
    @Test func aRemovedRuleCanBePutBack() async throws {
        let fixture = try Fixture()
        defer { fixture.close() }
        let model = fixture.model
        model.removalGrace = .seconds(60)
        let first = LocalRule(kind: .suffix, value: "one.example", exit: .direct)
        let second = LocalRule(kind: .suffix, value: "two.example", exit: .reject)
        model.updateRouting { $0.rules = [first, second] }
        model.removeFromRouting(first.value) { $0.rules.removeAll { $0.id == first.id } }
        #expect(model.routing.rules == [second] && model.removal?.name == "one.example")
        model.undoRemoval()
        #expect(model.routing.rules == [first, second] && model.removal == nil)

        // Once something else has changed, going back would undo that as well.
        model.removeFromRouting(first.value) { $0.rules.removeAll { $0.id == first.id } }
        model.updateRouting { $0.mode = .global }
        #expect(model.removal == nil)
        model.undoRemoval()
        #expect(model.routing.rules == [second] && model.routing.mode == .global)
        await model.shutdown()
    }

    @Test func aRemovedRuleSetKeepsItsListUntilItIsGoneForGood() async throws {
        let fixture = try Fixture()
        defer { fixture.close() }
        let model = fixture.model
        let set = RemoteRuleSet(name: "List", url: "https://example.invalid/list", behavior: .domain, exit: .direct)
        try model.restoreRuleEntries(["a.example"], for: set.id)
        model.updateRouting { $0.ruleSets = [set] }
        model.removalGrace = .seconds(60)
        model.removeRuleSet(set.id)
        #expect(model.routing.ruleSets.isEmpty && model.ruleEntries(set.id) == ["a.example"])
        model.undoRemoval()
        #expect(model.routing.ruleSets == [set] && model.ruleEntries(set.id) == ["a.example"])
        model.removalGrace = .milliseconds(20)
        model.removeRuleSet(set.id)
        for _ in 0..<100 where model.removal != nil { try await Task.sleep(for: .milliseconds(20)) }
        #expect(model.removal == nil && model.ruleEntries(set.id).isEmpty)
        await model.shutdown()
    }

    @Test func checkingAgainKeepsTheLastAnswersUntilNewOnesArrive() async throws {
        let gate = Gate()
        let run = NetworkCheckRun(
            exit: NetworkCheck.Exit(ipv4: "203.0.113.1"), names: true, sites: ["google": .unreachable],
            lookup: { await gate.wait(); return (NetworkCheck.Exit(ipv4: "203.0.113.2"), false) },
            probe: { _ in .limited(status: 403) })
        run.start(on: .stopped)
        #expect(run.running && run.waiting && run.exit?.ipv4 == "203.0.113.1" && run.sites.count == 1)
        run.stop()
        #expect(!run.running && !run.waiting && run.exit?.ipv4 == "203.0.113.1")
        run.start(on: .stopped)
        await gate.open()
        for _ in 0..<200 where run.running { try await Task.sleep(for: .milliseconds(10)) }
        #expect(run.exit?.ipv4 == "203.0.113.2" && run.names == false && run.sites.count == NetworkCheck.sites.count)
        // The same route says nothing new; another one makes the answers worthless.
        run.routeChanged(to: .stopped)
        #expect(run.exit != nil)
        run.routeChanged(to: .tun)
        #expect(run.exit == nil && run.names == nil && run.sites.isEmpty)
    }

    @Test func searchingForAnExitLeavesOnlyWhatMatches() {
        let first = UUID(), second = UUID()
        let group = CustomGroup(name: "Streaming")
        let names = [first: ["Tokyo 1", "Osaka 2"], second: ["Paris"]]
        let all = ExitMatches(query: " ", groups: [group], subscriptions: [first, second]) { names[$0] ?? [] }
        #expect(all.groups == [.group(group.id)] && all.sections.map(\.subscription) == [first, second])
        let some = ExitMatches(query: "osaka", groups: [group], subscriptions: [first, second]) { names[$0] ?? [] }
        #expect(some.groups.isEmpty && some.sections.count == 1 && some.first == .node(first, "Osaka 2"))
        #expect(ExitMatches(query: "stream", groups: [group], subscriptions: [first]) { names[$0] ?? [] }.first == .group(group.id))
        #expect(ExitMatches(query: "nowhere", groups: [group], subscriptions: [first]) { names[$0] ?? [] }.first == nil)
    }

    private actor Gate {
        private var opened = false
        private var waiting: [CheckedContinuation<Void, Never>] = []
        func wait() async { if !opened { await withCheckedContinuation { waiting.append($0) } } }
        func open() {
            opened = true
            waiting.forEach { $0.resume() }
            waiting = []
        }
    }

    @MainActor private final class Fixture {
        let model: AppModel
        private let defaults: UserDefaults
        private let suite: String
        private let folder: URL

        init() throws {
            let suite = "weave.tests.interaction.\(UUID())"
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent(suite)
            let defaults = try #require(UserDefaults(suiteName: suite))
            self.suite = suite
            self.folder = folder
            self.defaults = defaults
            let proxy = SystemProxyManager(transactionURL: folder.appendingPathComponent("proxy.json"), runCommand: { _, _ in
                throw WeaveMacError.message("No system commands expected")
            })
            model = AppModel(vault: SubscriptionVault(directory: folder, keyStore: MemoryKey()),
                             core: MihomoController(systemProxy: proxy), defaults: defaults,
                             ruleStore: RuleSetStore(directory: folder.appendingPathComponent("rules")),
                             traffic: TrafficStore(directory: folder),
                             policyStore: PolicyStore(file: folder.appendingPathComponent("policies.json")))
        }

        func close() {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: folder)
        }
    }

    private struct MemoryKey: SubscriptionKeyStore {
        func loadKey(createIfMissing: Bool) throws -> SymmetricKey { SymmetricKey(data: Data(repeating: 7, count: 32)) }
    }
}
