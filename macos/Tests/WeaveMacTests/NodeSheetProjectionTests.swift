import Foundation
import Testing
@testable import WeaveMac

@Suite("Node-sheet projection")
struct NodeSheetProjectionTests {
    private func reference(_ source: [String], query: String, byDelay: Bool,
                           label: (String) -> String, delay: (String) -> UInt32?) -> [String] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        var all = source
        if !trimmed.isEmpty { all = all.filter { label($0).localizedCaseInsensitiveContains(trimmed) } }
        if byDelay {
            func rank(_ name: String) -> UInt32 {
                guard let value = delay(name), value > 0 else { return .max }
                return value
            }
            all = all.enumerated().sorted { first, second in
                let a = rank(first.element), b = rank(second.element)
                return a == b ? first.offset < second.offset : a < b
            }.map(\.element)
        }
        return all
    }

    @Test func stableSourceNamesCaseInsensitiveAliasesAndCurrentDelays() {
        let source = ["🇭🇰 香港", "Tokyo", "a", "é", "Mexico", "zero", "missing"]
        var aliases = ["a": "Tokyo alternate", "Mexico": "México"]
        var delays: [String: UInt32] = ["🇭🇰 香港": 50, "Tokyo": 20, "a": 20, "é": 50, "zero": 0]
        func label(_ name: String) -> String { aliases[name] ?? ClashNodeNames.display(name) }
        for query in ["", " tokyo ", "香港", "MÉX", "not-found", "é"] {
            for sorted in [false, true] {
                let current = NodeSheetProjection.names(source, query: query, sortByDelay: sorted,
                                                       label: label, delay: { delays[$0] })
                let prior = reference(source, query: query, byDelay: sorted, label: label, delay: { delays[$0] })
                #expect(current.map { Array($0.utf8) } == prior.map { Array($0.utf8) })
            }
        }
        aliases["a"] = "changed"
        delays["a"] = 1
        #expect(NodeSheetProjection.names(source, query: "Tokyo", sortByDelay: true,
                                          label: label, delay: { delays[$0] }) == ["Tokyo"])
        #expect(NodeSheetProjection.names(source, query: "", sortByDelay: true,
                                          label: label, delay: { delays[$0] }).first == "a")
    }

    @Test func fiveThousandNodesOneDelayLookupPerMatchedRow() {
        let source = (0..<5_000).map { "Node \($0)" }
        let values: [String: UInt32] = Dictionary(uniqueKeysWithValues: source.enumerated().map {
            ($0.element, UInt32(($0.offset * 7919) % 767))
        })
        var baselineLookups = 0, candidateLookups = 0, candidateLabels = 0
        let before = reference(source, query: "", byDelay: true, label: { $0 }, delay: {
            baselineLookups += 1; return values[$0]
        })
        let after = NodeSheetProjection.names(source, query: "", sortByDelay: true, label: {
            candidateLabels += 1; return $0
        }, delay: {
            candidateLookups += 1; return values[$0]
        })
        #expect(before == after)
        #expect(candidateLabels == 0)
        #expect(candidateLookups == source.count)
        #expect(baselineLookups > candidateLookups)
        let unranked = NodeSheetProjection.names(source, query: "", sortByDelay: false, label: {
            candidateLabels += 1; return $0
        }, delay: {
            candidateLookups += 1; return values[$0]
        })
        #expect(unranked == source && candidateLabels == 0 && candidateLookups == source.count)
        print("WEAVE_NODE_PROJECTION nodes=5000 prior_delay_lookups=\(baselineLookups) candidate_delay_lookups=\(candidateLookups) stable_order_equal=true")
    }
}
