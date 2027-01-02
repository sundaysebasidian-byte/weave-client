import Foundation
import Testing
@testable import WeaveMac

struct PageResidenceTests {
    private enum Page: Hashable { case connection, routes, subscriptions, transfer, diagnostics, settings }
    private let start = ContinuousClock().now
    private func at(_ seconds: Int64) -> ContinuousClock.Instant { start.advanced(by: .seconds(seconds)) }

    @Test func sustainedNavigationCannotExtendAnUnrelatedHiddenPage() {
        var r = PageResidence<Page>(pinned: [.connection, .diagnostics], interval: .seconds(45))
        r.visit(.connection, at: at(0))
        r.visit(.subscriptions, at: at(10))
        r.visit(.routes, at: at(20))
        #expect(r.nextDeadline == at(65))
        r.visit(.transfer, at: at(30))
        r.visit(.settings, at: at(40))
        r.visit(.diagnostics, at: at(50))
        r.visit(.connection, at: at(60))
        #expect(r.nextDeadline == at(65))
        #expect(r.visit(.connection, at: at(65)) == Set([.subscriptions]))
        #expect(r.opened == Set([.connection, .routes, .transfer, .settings, .diagnostics]))
        #expect(r.nextDeadline == at(75))
        #expect(r.visit(.connection, at: at(95)) == Set([.routes, .transfer, .settings]))
        #expect(r.opened == Set([.connection, .diagnostics]))
        #expect(r.nextDeadline == nil)
        // The previous root task slept for 45s from the latest destination
        // change, not from the age of each hidden page.
        let legacyVisits: [(Int64, Page)] = [
            (0, .connection), (10, .subscriptions), (20, .routes), (30, .transfer),
            (40, .settings), (50, .diagnostics), (60, .connection)
        ]
        var legacyOpened = Set<Page>()
        var lastChange: Int64 = 0
        for (second, page) in legacyVisits {
            if second - lastChange >= 45 { legacyOpened.formIntersection([.connection, .diagnostics, page]) }
            legacyOpened.insert(page)
            lastChange = second
        }
        #expect(95 - lastChange < 45)
        #expect(legacyOpened.count == 6 && r.opened.count == 2)
        print("WEAVE_PAGE_RESIDENCE synthetic_clock_seconds=95 legacy_open=6 current_open=2 pinned_preserved=true")
    }

    @Test func revisitAtDeadlineKeepsLivePageAndGrantsNewAbsence() {
        var r = PageResidence<Page>(pinned: [.connection, .diagnostics], interval: .seconds(45))
        r.visit(.routes, at: at(0))
        r.visit(.settings, at: at(5))
        #expect(r.nextDeadline == at(50))
        #expect(r.visit(.routes, at: at(50)).isEmpty)
        #expect(r.opened == Set([.routes, .settings]))
        #expect(r.nextDeadline == at(95))
        r.visit(.connection, at: at(60))
        #expect(r.nextDeadline == at(95))
        #expect(r.visit(.connection, at: at(104)) == Set([.settings]))
        #expect(r.visit(.connection, at: at(105)) == Set([.routes]))
        #expect(r.opened == Set([.connection]))
    }

    @Test func retirementAtExactBoundAndNoWakeWhenAllPinned() {
        var r = PageResidence<Page>(pinned: [.connection, .diagnostics], interval: .seconds(45))
        r.visit(.diagnostics, at: at(0))
        #expect(r.nextDeadline == nil)
        r.visit(.transfer, at: at(1))
        r.visit(.connection, at: at(2))
        #expect(r.nextDeadline == at(47))
        #expect(r.visit(.connection, at: at(46)).isEmpty)
        #expect(r.visit(.connection, at: at(47)) == Set([.transfer]))
        #expect(r.nextDeadline == nil)
        #expect(r.visit(.connection, at: at(1000)).isEmpty)
        #expect(r.opened == Set([.connection, .diagnostics]))
    }
}
