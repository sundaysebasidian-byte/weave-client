import Foundation
import Testing
@testable import WeaveImport

@Suite("Line tools and traffic ledger")
struct LineToolsTests {
    private let id: [UInt8] = Array(1...12)

    private func response(_ attribute: [UInt8]) -> [UInt8] {
        [0x01, 0x01, 0x00, UInt8(attribute.count), 0x21, 0x12, 0xA4, 0x42] + id + attribute
    }

    @Test func mappedAddressesAreReadFromMatchingResponsesOnly() {
        // 203.0.113.5:54321 XORed with the magic cookie.
        let xor: [UInt8] = [0x00, 0x20, 0x00, 0x08, 0x00, 0x01, 0xF5, 0x23, 0xEA, 0x12, 0xD5, 0x47]
        #expect(STUN.mappedAddress(response(xor), id: id) == "203.0.113.5:54321")
        let plain: [UInt8] = [0x00, 0x01, 0x00, 0x08, 0x00, 0x01, 0x00, 0x50, 192, 0, 2, 7]
        #expect(STUN.mappedAddress(response(plain), id: id) == "192.0.2.7:80")
        #expect(STUN.mappedAddress(response(xor), id: Array(2...13)) == nil)
        #expect(STUN.mappedAddress(Array(response(xor).prefix(23)), id: id) == nil)
        #expect(STUN.request(id).count == 20)
    }

    @Test func latencySummaryCountsLossAndJitter() {
        let summary = LatencySummary([100, nil, 120, 90, nil])
        #expect(summary == LatencySummary([100, nil, 120, 90, nil]))
        #expect(summary.lost == 2 && summary.total == 5 && summary.median == 100)
        #expect(summary.best == 90 && summary.worst == 120 && summary.jitter == 25)
        #expect(LatencySummary([nil]).median == 0)
    }

    @Test func theLedgerKeepsDaysAndFlagsAnUnusualOne() {
        var ledger = TrafficLedger()
        for day in 1...3 { ledger.add(day: "2026-01-0\(day)", upload: 0, download: 200 << 20) }
        ledger.add(day: "2026-01-04", upload: 100, download: 2 << 30)
        ledger.attribute(day: "2026-01-04", app: "=cmd", exit: "Tokyo", bytes: 5)
        #expect(ledger.unusual(today: "2026-01-04") && !ledger.unusual(today: "2026-01-03"))
        #expect(ledger.csv().contains("2026-01-04,app,\"'=cmd\",5"))
        for day in 100..<200 { ledger.add(day: "2027-\(day)", upload: 1, download: 1) }
        #expect(ledger.days.count == TrafficLedger.keptDays)
    }
}
