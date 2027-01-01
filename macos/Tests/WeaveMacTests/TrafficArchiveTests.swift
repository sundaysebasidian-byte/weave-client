import Combine
import Foundation
import Testing
import WeaveCoreBroker
import WeaveImport
@testable import WeaveMac

@Suite("Traffic archive ownership and retention") @MainActor
struct TrafficArchiveTests {
    private func connection(_ id: String, _ bytes: UInt64) -> CoreConnection {
        CoreConnection(id: id, host: "example.invalid", port: 443, network: "tcp",
                       process: "/Applications/Example.app/Contents/MacOS/Example",
                       exit: "Test", rule: "", upload: 0, download: bytes, started: 1)
    }

    private func attributed(_ store: TrafficStore) -> Int64 {
        store.ledger.days.values.reduce(0) { $0 + ($1.apps["Example"] ?? 0) }
    }

    @Test func aReturningTopSnapshotConnectionDoesNotDoubleCountAndPublishesOnce() throws {
        let fixture = try Fixture()
        defer { fixture.close() }
        let store = fixture.store()
        var publications = 0
        let watch = store.$ledger.dropFirst().sink { _ in publications += 1 }
        defer { watch.cancel() }
        store.recordSnapshot(totalUpload: 10, totalDownload: 100, connections: [connection("A",100), connection("B",20)])
        #expect(publications == 1)
        #expect(attributed(store) == 120)
        store.record([])
        store.record([connection("B",20)])
        #expect(publications == 1)
        store.record([connection("A",120)])
        #expect(publications == 2)
        #expect(attributed(store) == 140)
        store.record([connection("A",110), connection("A",120)])
        #expect(attributed(store) == 140)
    }

    @Test func boundedHistoryEvictionNeverReaddsOldAbsoluteCounters() throws {
        let fixture = try Fixture()
        defer { fixture.close() }
        let store = fixture.store(capacity: 2)
        store.record([connection("A",100)])
        store.record([connection("B",20)])
        store.record([connection("C",30)])
        #expect(attributed(store) == 150)
        store.record([connection("A",120)])
        #expect(attributed(store) == 150) // evicted ID has an ambiguous history
        store.record([connection("A",135)])
        #expect(attributed(store) == 165)
        store.sessionEnded()
        store.record([connection("A",10)])
        #expect(attributed(store) == 175) // genuinely new core namespace
    }

    @Test func pauseAndResumeRejectsStaleInFlightSamplesAndDoesNotAddPausedHistory() throws {
        let fixture = try Fixture()
        defer { fixture.close() }
        let store = fixture.store()
        let original = store.policyEpoch
        store.recordSnapshot(totalUpload: 1, totalDownload: 100, connections: [connection("A",100)], epoch: original)
        let old = store.ledger
        store.setRetention(.paused)
        #expect(!store.recording)
        store.recordSnapshot(totalUpload: 5, totalDownload: 500, connections: [connection("A",500)], epoch: original)
        #expect(store.ledger == old)
        store.setRetention(.days90)
        let resumed = store.policyEpoch
        store.recordSnapshot(totalUpload: 2, totalDownload: 200, connections: [connection("A",200)], epoch: original)
        #expect(store.ledger == old)
        store.recordSnapshot(totalUpload: 5, totalDownload: 500, connections: [connection("A",500)], epoch: resumed)
        #expect(store.ledger == old)
        store.recordSnapshot(totalUpload: 8, totalDownload: 520, connections: [connection("A",520)], epoch: resumed)
        #expect(attributed(store) == 120)
        #expect(store.ledger.days[TrafficStore.day(fixture.date)]?.download == 120)
        store.clear()
        #expect(store.ledger.days.isEmpty)
        #expect(store.policyEpoch != resumed)
        store.recordSnapshot(totalUpload: 9, totalDownload: 600, connections: [connection("A",600)], epoch: resumed)
        #expect(store.ledger.days.isEmpty)
        store.recordSnapshot(totalUpload: 9, totalDownload: 600, connections: [connection("A",600), connection("unknown",4000)], epoch: store.policyEpoch)
        #expect(attributed(store) == 80)
        #expect(store.ledger.days[TrafficStore.day(fixture.date)]?.download == 80)
        store.recordSnapshot(totalUpload: 10, totalDownload: 610, connections: [connection("A",610), connection("unknown",4005)], epoch: store.policyEpoch)
        #expect(attributed(store) == 95)
        #expect(store.ledger.days[TrafficStore.day(fixture.date)]?.download == 90)
    }

    @Test func clearBeforeFirstActualTotalBaselinesUnknownHistory() throws {
        let fixture = try Fixture()
        defer { fixture.close() }
        let store = fixture.store()
        store.clear()
        let epoch = store.policyEpoch
        store.recordSnapshot(totalUpload: 10, totalDownload: 4000, connections: [connection("unknown",4000)], epoch: epoch)
        #expect(store.ledger.days.isEmpty)
        store.recordSnapshot(totalUpload: 10, totalDownload: 4005, connections: [connection("unknown",4005)], epoch: epoch)
        #expect(attributed(store) == 5)
        #expect(store.ledger.days[TrafficStore.day(fixture.date)]?.download == 5)
    }

    @Test func retentionUsesCalendarDaysAndPauseKeepsExistingArchiveAcrossRestart() throws {
        let fixture = try Fixture()
        defer { fixture.close() }
        var ledger = TrafficLedger()
        for offset in [0,6,7,30,89,100] {
            let date = try #require(Calendar.current.date(byAdding: .day, value: -offset, to: fixture.date))
            ledger.add(day: TrafficStore.day(date), upload: 1, download: 2, limit: nil)
        }
        try JSONEncoder().encode(ledger).write(to: fixture.directory.appendingPathComponent("traffic.json"))
        let store = fixture.store()
        #expect(store.retention == .recentRecords90)
        #expect(store.ledger.days.count == 6) // old sparse history not silently pruned
        store.setRetention(.paused)
        #expect(store.ledger == ledger)
        let restored = fixture.store()
        #expect(restored.retention == .paused)
        #expect(restored.ledger == ledger)
        #expect(restored.wouldPrune(.days7))
        restored.setRetention(.days7)
        #expect(restored.ledger.days.count == 2)
        #expect(fixture.store().ledger.days.count == 2)
        #expect(fixture.store().retention == .days7)
    }

    @Test func chartWindowKeepsTheThirtyCalendarSlotsAndDoesNotInventMissingDays() throws {
        let date = try #require(Calendar.current.date(from: DateComponents(year: 2027, month: 1, day: 15, hour: 12)))
        var ledger = TrafficLedger()
        for key in ["2026-12-16", "2026-12-17", "2027-01-12", "2027-01-15", "2027-01-16"] {
            ledger.add(day: key, upload: 1, download: 2, limit: nil)
        }
        let window = TrafficStore.chartWindow(ledger, at: date)
        #expect(window.days.count == 30)
        #expect(Set(window.days).count == 30)
        #expect(window.days.first == "2026-12-17")
        #expect(window.days.last == "2027-01-15")
        #expect(window.days.contains("2027-01-14"))
        #expect(window.recorded.map(\.day) == ["2026-12-17", "2027-01-12", "2027-01-15"])
        #expect(window.recorded.allSatisfy { $0.value.total == 3 })
    }

    @Test func aCombinedSnapshotUsesOneCalendarDayAndAResetRebindsBothCounters() throws {
        let fixture = try Fixture()
        defer { fixture.close() }
        var instant = Calendar.current.startOfDay(for: fixture.date).addingTimeInterval(-1)
        let prior = TrafficStore.day(instant)
        let store = TrafficStore(directory: fixture.directory, defaults: fixture.defaults, now: {
            defer { instant = instant.addingTimeInterval(2) }
            return instant
        })
        store.recordSnapshot(totalUpload: 100, totalDownload: 100, connections: [connection("A",100)])
        #expect(store.ledger.days.count == 1)
        #expect(store.ledger.days[prior]?.total == 200)
        #expect(store.ledger.days[prior]?.apps["Example"] == 100)
        store.recordSnapshot(totalUpload: 110, totalDownload: 10, connections: [connection("A",10)])
        #expect(store.ledger.days.values.reduce(0) { $0 + $1.upload } == 210)
        #expect(store.ledger.days.values.reduce(0) { $0 + $1.download } == 110)
        #expect(attributed(store) == 110)
    }

    @Test func aggregateAndRankingSaturateInsteadOfOverflowing() {
        var ledger = TrafficLedger()
        ledger.add(day: "2027-01-01", upload: Int64.max, download: Int64.max)
        ledger.add(day: "2027-01-01", upload: 1, download: 1)
        ledger.attribute(day: "2027-01-01", samples: [("A","B",Int64.max),("A","B",1)])
        #expect(ledger.days["2027-01-01"]?.total == Int64.max)
        #expect(ledger.days["2027-01-01"]?.apps["A"] == Int64.max)
        #expect(!ledger.unusual(today: "2027-01-01"))
    }

    private struct Fixture {
        let name = "WeaveTrafficTest.\(UUID())"
        let directory: URL
        let defaults: UserDefaults
        let date = Date(timeIntervalSince1970: 1_800_000_000)
        init() throws {
            directory = FileManager.default.temporaryDirectory.appendingPathComponent(name)
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            defaults = try #require(UserDefaults(suiteName: name))
        }
        @MainActor func store(capacity: Int = 4096) -> TrafficStore {
            TrafficStore(directory: directory, defaults: defaults, capacity: capacity, now: { date })
        }
        func close() {
            defaults.removePersistentDomain(forName: name)
            try? FileManager.default.removeItem(at: directory)
        }
    }
}
