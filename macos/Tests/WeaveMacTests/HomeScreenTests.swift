import AppKit
import SwiftUI
import Testing
@testable import WeaveMac

@Suite("Home screen") @MainActor
struct HomeScreenTests {
    @Test func monogramReadsFlagsAndWholeWords() {
        #expect(ExitMonogram.of("🇯🇵 东京 01") == "JP")
        #expect(ExitMonogram.of("香港 IEPL") == "HK")
        #expect(ExitMonogram.of("US-usa-02") == "US")
        #expect(ExitMonogram.of("印度尼西亚 1") == "ID")
        #expect(ExitMonogram.of("Jerusalem") == nil)
    }

    @Test func theLoopCrossesOnlyWhenItIsLargeEnough() {
        #expect(OneStroke.crossing(span: 100, radius: 10) == nil)
        #expect(OneStroke.crossing(span: 100, radius: 50) != nil)
        #expect(OneStroke.visiblePoints(reveal: 0, writing: true) >= 2)
        #expect(OneStroke.visiblePoints(reveal: 0.3, writing: false) == OneStroke.count)
    }

    @Test func readingsAreShortAndReadable() {
        #expect(HomeDisplay.rate(512) == "512 B/s")
        #expect(HomeDisplay.rate(218 * 1024) == "218 KB/s")
        #expect(HomeDisplay.rate(3_565_158) == "3.4 MB/s")
        #expect(HomeDisplay.duration(1457) == "00:24:17")
    }

    /// Writes the home screen's main states as pictures for review, when a directory is named.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func snapshots() throws {
        let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let subscription = MacSubscription(id: UUID(), name: "示例订阅", source: "", payload: "", nodeCount: 12,
                                           updatedAt: .distantPast)
        var idle = HomeDisplay(message: "尚未连接", subscriptions: [subscription],
                               selectedSubscriptionID: subscription.id, canToggle: true)
        var connected = idle
        connected.state = .tun
        connected.canStop = true
        connected.since = Date(timeIntervalSinceNow: -1457)
        connected.selectedNode = "香港 01"
        connected.reading.latency = .milliseconds(46)
        for value in [20, 28, 24, 40, 36, 62, 50, 74, 58, 50, 66, 90, 72, 60, 64, 48, 55, 70, 52, 60] {
            connected.reading.record(upload: 218 * 1024, download: value * 58_000)
        }
        var failed = idle
        failed.state = .failed
        failed.message = "TUN 启动失败 · 请先在设置中安装 TUN 服务"
        failed.needsService = true
        idle.useTun = true
        for (name, display, size) in [("connected", connected, NSSize(width: 1080, height: 720)),
                                      ("idle", idle, NSSize(width: 1080, height: 720)),
                                      ("failed", failed, NSSize(width: 900, height: 620))] {
            for appearance in [NSAppearance.Name.aqua, .darkAqua] {
                try render(WeaveShell(destination: .constant(.connection)) {
                    // The window's toolbar takes this much above the page.
                    HomeScreen(display: display, active: false).padding(.top, 52)
                },
                           size: size, appearance: appearance,
                           to: directory.appendingPathComponent("\(name)-\(appearance == .aqua ? "light" : "dark").png"))
            }
        }
    }

    private func render(_ view: some View, size: NSSize, appearance: NSAppearance.Name, to url: URL) throws {
        _ = NSApplication.shared
        let window = NSWindow(contentRect: NSRect(origin: .zero, size: size), styleMask: [.borderless],
                              backing: .buffered, defer: false)
        window.appearance = NSAppearance(named: appearance)
        let host = NSHostingView(rootView: view.frame(width: size.width, height: size.height))
        host.frame = NSRect(origin: .zero, size: size)
        window.contentView = host
        host.layoutSubtreeIfNeeded()
        RunLoop.current.run(until: Date(timeIntervalSinceNow: 0.5))
        let bitmap = try #require(host.bitmapImageRepForCachingDisplay(in: host.bounds))
        host.cacheDisplay(in: host.bounds, to: bitmap)
        try #require(bitmap.representation(using: .png, properties: [:])).write(to: url)
    }
}
