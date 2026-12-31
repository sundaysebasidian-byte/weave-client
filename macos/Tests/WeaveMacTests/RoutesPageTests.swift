import AppKit
import CryptoKit
import Darwin
import SwiftUI
import Testing
import WeaveCoreRuntime
@testable import WeaveMac

/// A long rule list used to build every row, with its switch and popover, and keep them for good.
@Suite("Routes page", .serialized) @MainActor
struct RoutesPageTests {
    /// Runs with the page pictures: laying out a whole page holds the main thread other tests need.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func aLongRuleListBuildsOnlyTheRowsNearTheWindow() async throws {
        _ = NSApplication.shared
        let scratch = FileManager.default.temporaryDirectory.appendingPathComponent("WeaveRoutes-\(UUID())")
        let suite = "WeaveRoutes.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: scratch)
        }
        let vault = SubscriptionVault(directory: scratch, keyStore: MemoryKey())
        let proxy = SystemProxyManager(transactionURL: scratch.appendingPathComponent("proxy.json"), runCommand: { _, _ in
            throw WeaveMacError.message("No system commands expected")
        })
        let model = AppModel(vault: vault, core: MihomoController(systemProxy: proxy), defaults: defaults,
                             traffic: TrafficStore(directory: scratch),
                             policyStore: PolicyStore(file: scratch.appendingPathComponent("policies.json")))
        // The size of the library the growth was measured with.
        model.updateRouting { settings in
            settings.rules = (0..<83).map { LocalRule(kind: .suffix, value: "rule-\($0).example.com", exit: .direct) }
            settings.dnsRules = (0..<19).map { DomainOverride(domain: "+.dns-\($0).example.com", value: "tls://dns.example.com") }
        }
        let empty = NSHostingView(rootView: Color.clear.frame(width: 1080, height: 720))
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1080, height: 720), styleMask: [.borderless],
                              backing: .buffered, defer: false)
        window.isReleasedWhenClosed = false
        window.contentView = empty
        window.orderFrontRegardless()
        defer { window.orderOut(nil) }
        try await settle()
        let before = Usage.now
        let page = NSHostingView(rootView: RoutesView().environmentObject(model).environmentObject(vault)
            .frame(width: 1080, height: 720))
        page.frame = NSRect(x: 0, y: 0, width: 1080, height: 720)
        window.contentView = page
        page.layoutSubtreeIfNeeded()
        try await settle()
        let after = Usage.now
        let views = descendants(of: page)
        let switches = views.filter { $0 is NSSwitch }.count
        print("ROUTES switches \(switches) views \(views.count) blocks +\(after.blocks - before.blocks)",
              "heap +\((after.heap - before.heap) / 1024) KiB footprint +\((after.footprint - before.footprint) / 1024) KiB")
        #expect(switches > 0)
        #expect(switches < 60)
    }

    /// In short turns, as other tests share the main thread.
    private func settle() async throws {
        for _ in 0..<10 {
            turn()
            try await Task.sleep(for: .milliseconds(20))
        }
    }

    private func turn() { RunLoop.current.run(until: Date(timeIntervalSinceNow: 0.02)) }

    private func descendants(of view: NSView) -> [NSView] {
        view.subviews + view.subviews.flatMap(descendants)
    }

    private struct Usage {
        var blocks: Int, heap: Int, footprint: Int

        static var now: Usage {
            var zone = malloc_statistics_t()
            malloc_zone_statistics(nil, &zone)
            var info = rusage_info_current()
            _ = withUnsafeMutablePointer(to: &info) {
                $0.withMemoryRebound(to: rusage_info_t?.self, capacity: 1) { proc_pid_rusage(getpid(), RUSAGE_INFO_CURRENT, $0) }
            }
            return Usage(blocks: Int(zone.blocks_in_use), heap: Int(zone.size_in_use), footprint: Int(info.ri_phys_footprint))
        }
    }

    private struct MemoryKey: SubscriptionKeyStore {
        func loadKey(createIfMissing: Bool) throws -> SymmetricKey { SymmetricKey(size: .bits256) }
    }
}
