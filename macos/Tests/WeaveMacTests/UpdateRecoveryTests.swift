import Foundation
import Testing
import WeaveCoreBroker
@testable import WeaveMac

@Suite("Installer and history recovery") @MainActor
struct UpdateRecoveryTests {
    enum Failure: Error { case validation, relaunch }

    @Test func clockRollbackCannotDisableUpdates() {
        let now = Date()
        #expect(AppUpdater.checkDue(last: nil, now: now))
        #expect(AppUpdater.checkDue(last: now.addingTimeInterval(60), now: now))
        #expect(!AppUpdater.checkDue(last: now, now: now))
        #expect(AppUpdater.checkDue(last: now.addingTimeInterval(-86400), now: now))
    }

    @Test(arguments: [0, 1, 2])
    func stagedBundleRollback(_ failure: Int) throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let current = dir.appendingPathComponent("Weave.app"), next = dir.appendingPathComponent("New.app")
        for (folder, text) in [(current, "before"), (next, "after")] {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data(text.utf8).write(to: folder.appendingPathComponent("marker"))
        }
        func value(_ folder: URL) throws -> String { try String(contentsOf: folder.appendingPathComponent("marker"), encoding: .utf8) }
        do {
            let old = try AppUpdater.replace(current, with: next, validate: { installed in
                #expect(try value(installed) == "after")
                if failure == 1 { throw Failure.validation }
            }, launch: { if failure == 2 { throw Failure.relaunch } })
            #expect(failure == 0)
            #expect(try value(old) == "before")
            #expect(try value(current) == "after")
        } catch is Failure {
            #expect(failure > 0)
            #expect(try value(current) == "before")
        }
    }

    @Test func filteredCloseIsFrozenToOneSessionAndCannotExpandToAll() {
        let session = UUID()
        let first = CoreConnection(id: "a", host: "example.invalid", port: 443, network: "tcp", process: "/Safari.app/test",
                                   exit: "Demo", rule: "Match", upload: 10, download: 90, started: 1)
        var second = first
        second.id = "b"
        second.network = "udp"
        second.port = 53
        let list = [first, second]
        for query in ["udp", "53", " UDP "] {
            let plan = ClosePlan(session: session, ids: ClosePlan.matches(list, query: query).map(\.id))
            #expect(plan.requests(for: session) == ["b"])
            #expect(plan.requests(for: UUID()).isEmpty)
        }
        #expect(ClosePlan(session: session, ids: []).requests(for: session).isEmpty)
        #expect(ClosePlan(session: session, ids: nil).requests(for: session) == [nil])
    }

    @Test func hiddenWindowKeepsRateHistoryWithoutReplayingAReset() throws {
        let start = ContinuousClock.now
        var source = TrafficInterval()
        let initial = source.observe(upload: 10, download: 20, at: start)
        #expect(initial == nil)
        let next = source.observe(upload: 40, download: 220, at: start.advanced(by: .seconds(10)))
        let sample = try #require(next)
        #expect(sample.upload == 3 && sample.download == 20)
        let reset = source.observe(upload: 1, download: 2, at: start.advanced(by: .seconds(20)))
        #expect(reset == nil)
        let sameTime = source.observe(upload: 1, download: 2, at: start.advanced(by: .seconds(20)))
        #expect(sameTime == nil)
    }

    @Test func clearDoesNotRecountOpenConnections() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let history = TrafficStore(directory: dir)
        var c = CoreConnection(id: "a", host: "example.invalid", port: 443, network: "tcp", process: "/Safari.app/test",
                               exit: "Demo", rule: "Match", upload: 10, download: 90, started: 1)
        history.record(totalUpload: 10, totalDownload: 90)
        history.record([c])
        history.clear()
        c.download += 7
        history.record(totalUpload: 10, totalDownload: 97)
        history.record([c])
        history.sessionEnded()
        let day = try #require(TrafficStore(directory: dir).ledger.days[TrafficStore.day()])
        #expect(day.total == 7 && day.apps["Safari"] == 7)
    }
}
