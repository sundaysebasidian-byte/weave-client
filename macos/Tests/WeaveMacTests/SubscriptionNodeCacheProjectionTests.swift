import Foundation
import Testing
import WeaveCoreRuntime
import WeaveImport
@testable import WeaveMac

@Suite("Strict subscription node-cache projection")
struct SubscriptionNodeCacheProjectionTests {
    private let fixture = """
    proxies:
    - {name: Relay, type: socks5, server: relay.invalid, port: 1080}
    - {name: Exit, type: socks5, server: exit.invalid, port: 1081, dialer-proxy: Relay}
    - {name: Retired, type: socks5, server: old.invalid, port: 1082}
    - {name: Plain, type: socks5, server: plain.invalid, port: 1083}
    - {name: Copy, type: socks5, server: plain.invalid, port: 1083}
    - {name: '🇭🇰 Flag x2', type: socks5, server: flag.invalid, port: 1084}
    """
    private let all = ["Relay", "Exit", "Retired", "Plain", "Copy", "🇭🇰 Flag x2"]

    private func options(_ transform: (inout SubscriptionOptions) -> Void) -> SubscriptionOptions {
        var value = SubscriptionOptions()
        transform(&value)
        return value
    }

    private func subscription(_ payload: String, _ options: SubscriptionOptions) -> MacSubscription {
        MacSubscription(id: UUID(), name: "fixture", source: "", payload: payload,
                        nodeCount: 6, updatedAt: Date(timeIntervalSinceReferenceDate: 0), options: options)
    }

    // Frozen, independent .054 reference, including the old reserialization
    // and full strict name parse. Do not invoke the candidate exclusion helper.
    private func referenceEffective(_ subscription: MacSubscription) throws -> MacSubscription {
        let options = subscription.settings
        guard !options.hidden.isEmpty || !options.hiddenWords.isEmpty || options.maxMultiplier != nil || options.mergeDuplicates else {
            return subscription
        }
        let document = try ClashProviderDocument(subscription.payload)
        var excluded = options.mergeDuplicates ? try document.duplicates() : []
        for name in document.names {
            let label = options.aliases[name] ?? ClashNodeNames.display(name)
            if options.hidden.contains(name) || NodeFilter.hides(label, words: options.hiddenWords) ||
                options.maxMultiplier.map({ limit in (NodeFilter.multiplier(label) ?? 0) > limit }) == true {
                excluded.insert(name)
            }
        }
        let dialers = document.dialers
        var offered = document.names.filter { !excluded.contains($0) }
        while let name = offered.popLast() {
            if let dialer = dialers[name], excluded.remove(dialer) != nil { offered.append(dialer) }
        }
        guard !excluded.isEmpty else { return subscription }
        guard excluded.count < document.names.count else {
            throw WeaveMacError.message("过滤后没有可用节点，请调整这个订阅的过滤设置")
        }
        var result = subscription
        result.payload = try document.sanitized(excluding: excluded)
        result.nodeCount = document.names.count - excluded.count
        return result
    }

    private func referenceNames(_ value: MacSubscription) -> [String] {
        guard let filtered = try? referenceEffective(value) else { return [] }
        return ClashNodeNames.parse(filtered.payload)
    }

    private func compare(_ value: MacSubscription, expected: [String], _ name: String) {
        #expect(referenceNames(value) == expected, Comment(rawValue: name))
        #expect(SubscriptionNodes.names(value) == expected, Comment(rawValue: name))
        let before = Result { try referenceEffective(value) }
        let after = Result { try SubscriptionNodes.effective(value) }
        switch (before, after) {
        case let (.success(a), .success(b)):
            #expect(a == b, Comment(rawValue: name))
            #expect(a.payload.utf8.elementsEqual(b.payload.utf8), Comment(rawValue: name))
        case let (.failure(a), .failure(b)):
            #expect(a.localizedDescription == b.localizedDescription, Comment(rawValue: name))
        default:
            Issue.record("Changed the effective provider outcome: \(name)")
        }
    }

    @Test func exactOrderedNamesEffectivePayloadAndFailures() {
        let pairs: [(String, SubscriptionOptions, [String])] = [
            ("default", options { _ in }, all),
            ("no-op word", options { $0.hiddenWords = ["not-present"] }, all),
            ("unknown hidden name", options { $0.hidden = ["not-present"] }, all),
            ("no-op multiplier", options { $0.maxMultiplier = 3 }, all),
            ("retained relay", options { $0.hidden = ["Relay"] }, all),
            ("identifier exclusion", options { $0.hidden = ["Plain"] }, all.filter { $0 != "Plain" }),
            ("matching word", options { $0.hiddenWords = ["Retired"] }, all.filter { $0 != "Retired" }),
            ("alias matching", options { $0.aliases = ["Plain": "Private"]; $0.hiddenWords = ["Private"] }, all.filter { $0 != "Plain" }),
            ("multiplier matching", options { $0.maxMultiplier = 1 }, all.filter { $0 != "🇭🇰 Flag x2" }),
            ("duplicate", options { $0.mergeDuplicates = true }, all.filter { $0 != "Copy" }),
            ("all hidden", options { $0.hidden = Set(all) }, [])
        ]
        for (name, settings, expected) in pairs {
            compare(subscription(fixture, settings), expected: expected, name)
        }
        let anchor = """
        defaults: &defaults {type: socks5, server: example.invalid, port: 1080}
        proxies:
        - {<<: *defaults, name: '0123'}
        - {<<: *defaults, name: '香港 🇭🇰'}
        """
        compare(subscription(anchor, options { $0.hiddenWords = ["not-present"] }), expected: ["0123", "香港 🇭🇰"], "valid anchored no-op")
        for (index, malformed) in [
            "proxies: [",
            "proxies: [{name: same, type: socks5}, {name: same, type: socks5}]",
            "proxies: [{name: missing-type}]",
            "proxies: [{name: ok, type: socks5}]\n---\nproxies: []"
        ].enumerated() {
            compare(subscription(malformed, options { $0.hiddenWords = ["not-present"] }), expected: [], "malformed filtered \(index)")
            compare(subscription(malformed, options { _ in }), expected: [], "malformed default \(index)")
        }
    }

    @Test func noOpFilterReferenceAndCandidateProduceAllFiveHundredNames() throws {
        let nodes = (1...500).map { "Node \($0)" }
        let payload = "proxies:\n" + nodes.map {
            "- {name: '\($0)', type: socks5, server: example.invalid, port: 1080}"
        }.joined(separator: "\n")
        let item = subscription(payload, options { $0.hiddenWords = ["no fixture match"] })
        #expect(referenceNames(item) == nodes)
        #expect(SubscriptionNodes.names(item) == nodes)
        // Diagnostic only: exact matched operations under the ordinary native
        // test suite, no threshold/guarantee or process-memory attribution.
        var observations: [Double] = []
        for candidate in [false, true, true, false] {
            let start = ContinuousClock.now
            let actual = candidate ? SubscriptionNodes.names(item) : referenceNames(item)
            let d = start.duration(to: .now).components
            #expect(actual == nodes)
            observations.append(Double(d.seconds) + Double(d.attoseconds) / 1e18)
        }
        let json = try JSONSerialization.data(withJSONObject: ["nodes": nodes.count,
            "order": "old,new,new,old", "seconds": observations] as [String: Any], options: [.sortedKeys])
        print("WEAVE_NODE_CACHE_MATCHED_DIAGNOSTIC " + String(decoding: json, as: UTF8.self))
    }
}
