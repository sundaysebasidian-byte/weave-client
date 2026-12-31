import AppKit
import CryptoKit
import ImageIO
import SwiftUI
import Testing
import WeaveCoreRuntime
@testable import WeaveMac

@Suite("Home screen", .serialized) @MainActor
struct HomeScreenTests {
    @Test func monogramReadsFlagsAndWholeWords() {
        #expect(ExitMonogram.of("🇯🇵 东京 01") == "JP")
        #expect(ExitMonogram.of("香港 IEPL") == "HK")
        #expect(ExitMonogram.of("US-usa-02") == "US")
        #expect(ExitMonogram.of("印度尼西亚 1") == "ID")
        #expect(ExitMonogram.of("Jerusalem") == nil)
    }

    @Test func loopIsRoundWithACoincidentHorizontalTangent() {
        for width: CGFloat in [320, 618, 1080, 1440, 2800] {
            for r: CGFloat in [0, 0.2, 18, 32, 42] {
                let stroke = OneStroke(x0: 0, x1: width, base: 112, radius: r,
                                       drift: 5, driftPhase: 1, sag: 0, drawn: OneStroke.count,
                                       maxWidth: 2.3, minWidth: 0.25)
                let a = OneStroke.join, b = a + OneStroke.turn
                #expect(stroke.points[a] == stroke.points[b])
                #expect(stroke.points[a] == CGPoint(x: width / 2, y: 112))
                for i in a...b {
                    let p = stroke.points[i]
                    #expect(abs(hypot(p.x - width / 2, p.y - 112 + r) - r) < 0.00001)
                    #expect(stroke.widths[i] == 2.3)
                }
                for i in [a, b] {
                    let p = stroke.points[i - 1], q = stroke.points[i + 1]
                    #expect(q.x > p.x)
                    #expect(abs(q.y - p.y) < 0.04 * (q.x - p.x))
                }
            }
        }
        #expect(OneStroke.visiblePoints(reveal: 0, writing: true) >= 2)
        #expect(OneStroke.visiblePoints(reveal: 0.3, writing: false) == OneStroke.count)
    }

    @Test func reversalStartsAtCurrentPoseAndReduceMotionDoesNotReplayIt() {
        let m = StrandMotion()
        let start = Date()
        _ = m.advance(to: start, stage: .idle, parted: false, animated: true)
        _ = m.advance(to: start, stage: .weaving, parted: false, animated: true)
        let now = start.addingTimeInterval(0.7)
        let before = m.advance(to: now, stage: .weaving, parted: false, animated: true)
        let after = m.advance(to: now, stage: .idle, parted: false, animated: true)
        #expect(before.tension > 0 && after.tension == before.tension)
        let still = m.advance(to: now, stage: .woven, parted: false, animated: false)
        #expect(still.tension == 1 && still.glint == 0)
        #expect(m.advance(to: now, stage: .woven, parted: false, animated: true).tension == 1)
    }

    @Test func readingsAreShortAndReadable() {
        #expect(HomeDisplay.rate(512) == "512 B/s")
        #expect(HomeDisplay.rate(218 * 1024) == "218 KB/s")
        #expect(HomeDisplay.rate(3_565_158) == "3.4 MB/s")
        #expect(HomeDisplay.duration(1457) == "00:24:17")
    }

    // Check the rendered ring as well as the centreline. This catches compositing seams
    // and gaps caused by the exit-failure treatment, including at the shared tangent.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func circleHasInkAtEveryAngle() throws {
        let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let prior = WeavePalette.current
        defer { WeavePalette.current = prior }
        WeavePalette.current = .light
        for scale in [1, 2] {
            for parted in [false, true] {
                let view = WeaveStrands(stage: .woven, parted: parted, active: false)
                    .frame(width: 620, height: 180).background(Color.white)
                    .environment(\.colorScheme, .light)
                let renderer = ImageRenderer(content: view)
                renderer.scale = CGFloat(scale)
                let bitmap = NSBitmapImageRep(cgImage: try #require(renderer.cgImage))
                #expect(bitmap.pixelsWide == 620 * scale && bitmap.pixelsHigh == 180 * scale)
                let file = directory.appendingPathComponent("ring-\(parted ? "broken-exit" : "connected")-\(scale)x.png")
                try #require(bitmap.representation(using: .png, properties: [:])).write(to: file)
                var gaps = 0
                for degree in 0..<360 {
                    let angle = Double(degree) * .pi / 180
                    let x = Int((310 + 37.8 * cos(angle)) * Double(scale))
                    let y = Int((90 + 37.8 * sin(angle)) * Double(scale))
                    guard let c = bitmap.colorAt(x: x, y: y)?.usingColorSpace(.sRGB) else {
                        gaps += 1
                        continue
                    }
                    if c.greenComponent > 0.83 && c.redComponent > 0.83 { gaps += 1 }
                }
                print("Ring coverage \(file.lastPathComponent) \(360 - gaps)/360")
                #expect(gaps == 0)
            }
        }
    }

    /// Sample the actual composited NSHostingView, including an interrupted
    /// transition. Never record another window, the desktop or a user's library.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func nativeMotion() throws {
        _ = NSApplication.shared
        let dir = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let prior = WeavePalette.current
        WeavePalette.current = .light
        defer { WeavePalette.current = prior }
        let rect = NSRect(x: 0, y: 0, width: 620, height: 180)
        let window = NSWindow(contentRect: rect, styleMask: [.borderless], backing: .buffered, defer: false)
        window.appearance = NSAppearance(named: .aqua)
        func strands(_ stage: WeaveStage, _ parted: Bool) -> some View {
            WeaveStrands(stage: stage, parted: parted).frame(width: 620, height: 180).background(Color.white)
        }
        let host = NSHostingView(rootView: strands(.idle, false))
        host.frame = rect
        window.contentView = host
        window.center()
        window.makeKeyAndOrderFront(nil)
        defer { window.orderOut(nil) }
        let stages: [(WeaveStage, Bool, Int)] = [(.idle,false,5),(.weaving,false,16),(.woven,false,22),
            (.woven,true,15),(.idle,false,7),(.weaving,false,6),(.frayed,false,20),(.idle,false,19)]
        let file = dir.appendingPathComponent("native-window.gif")
        let encoder = try #require(CGImageDestinationCreateWithURL(file as CFURL, "com.compuserve.gif" as CFString,
            stages.reduce(0) { $0 + $1.2 }, nil))
        CGImageDestinationSetProperties(encoder, [kCGImagePropertyGIFDictionary:[kCGImagePropertyGIFLoopCount:0]] as CFDictionary)
        var frames = Set<SHA256.Digest>()
        var frame = 0
        let start = Date()
        var at = start
        var csv = "t,stage,parted\n"
        for (stage, parted, count) in stages {
            host.rootView = strands(stage, parted)
            for _ in 0..<count {
                at = at.addingTimeInterval(0.10)
                RunLoop.current.run(until: at)
                try autoreleasepool {
                    host.layoutSubtreeIfNeeded()
                    let bitmap = try #require(host.bitmapImageRepForCachingDisplay(in: host.bounds))
                    host.cacheDisplay(in: host.bounds, to: bitmap)
                    csv += "\(Date().timeIntervalSince(start)),\(stage),\(parted)\n"
                    let image = try #require(bitmap.cgImage)
                    let bytes = try #require(bitmap.representation(using: .png, properties: [:]))
                    frames.insert(SHA256.hash(data: bytes))
                    if [12, 38, 55, 67, 87].contains(frame) {
                        try bytes.write(to: dir.appendingPathComponent("frame-\(frame).png"))
                    }
                    frame += 1
                    CGImageDestinationAddImage(encoder, image, [kCGImagePropertyGIFDictionary:[kCGImagePropertyGIFDelayTime:0.10]] as CFDictionary)
                }
            }
        }
        #expect(CGImageDestinationFinalize(encoder))
        try csv.write(to: dir.appendingPathComponent("motion.csv"), atomically: true, encoding: .utf8)
        print("DISTINCT frames", frames.count, "reduce-motion", NSWorkspace.shared.accessibilityDisplayShouldReduceMotion)
        // A reduce-motion host may draw one static frame per state.
        #expect(frames.count > (NSWorkspace.shared.accessibilityDisplayShouldReduceMotion ? 2 : 20))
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
        for palette in [WeavePalette.sunrise, .waterLilies, .poppy, .twilight] {
            WeavePalette.current = palette
            for appearance in [NSAppearance.Name.aqua, .darkAqua] {
                let mode = appearance == .aqua ? "light" : "dark"
                try render(WeaveShell(destination: .constant(.connection)) {
                    HomeScreen(display: appearance == .aqua ? connected : idle, active: false).padding(.top, 52)
                }, size: NSSize(width: 1080, height: 720), appearance: appearance,
                           to: directory.appendingPathComponent("painted-\(palette)-\(mode).png"))
            }
        }
        WeavePalette.current = .sunrise
        try render(WeaveShell(destination: .constant(.connection)) {
            HomeScreen(display: failed, active: false).padding(.top, 52)
        }, size: NSSize(width: 1440, height: 900), appearance: .aqua, to: directory.appendingPathComponent("painted-failed-wide.png"))
        WeavePalette.current = .system
        defer { Localization.current = .zhHans }
        for palette in [WeavePalette.light, .dark, .whiteGreen, .paper] {
            WeavePalette.current = palette
            try render(WeaveShell(destination: .constant(.connection)) {
                HomeScreen(display: connected, active: false).padding(.top, 52)
            }, size: NSSize(width: 900, height: 620), appearance: palette.appearance ?? .aqua,
                       to: directory.appendingPathComponent("solid-\(palette).png"))
        }
        WeavePalette.current = .system
        for language in WeaveLanguage.allCases {
            Localization.current = language
            try render(WeaveShell(destination: .constant(.connection)) {
                HomeScreen(display: connected, active: false).padding(.top, 52)
                    .environment(\.dynamicTypeSize, .xxLarge)
                    .environment(\.layoutDirection, language == .ar ? .rightToLeft : .leftToRight)
            }, size: NSSize(width: 900, height: 620), appearance: .aqua,
                       to: directory.appendingPathComponent("connected-\(language.rawValue).png"))
        }
    }

    /// The other pages with some content, so their layout can be reviewed without a Mac.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func pageSnapshots() async throws {
        let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let scratch = FileManager.default.temporaryDirectory.appendingPathComponent("WeavePages-\(UUID())")
        let suite = "WeavePages.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: scratch)
            Localization.current = .zhHans
        }
        let vault = SubscriptionVault(directory: scratch, keyStore: MemoryKey())
        try await vault.importTransfer(["示例订阅", "备用订阅"].map {
            TransferSubscription(name: $0, source: "https://example.invalid/sub",
                                 payload: "proxies: [{name: '香港 01', type: http, server: example.invalid, port: 9}]")
        })
        let proxy = SystemProxyManager(transactionURL: scratch.appendingPathComponent("proxy.json"), runCommand: { _, _ in
            throw WeaveMacError.message("No system commands expected")
        })
        let model = AppModel(vault: vault, core: MihomoController(systemProxy: proxy), defaults: defaults)
        try render(MiniStatus(model: model), size: NSSize(width: 328, height: 136), appearance: .aqua,
                   to: directory.appendingPathComponent("mini.png"))
        defaults.set(true, forKey: "weave.macos.app-lock")
        let locked = AppModel(vault: vault, core: MihomoController(systemProxy: proxy), defaults: defaults)
        #expect(locked.preferences.locked)
        try render(MiniStatus(model: locked), size: NSSize(width: 328, height: 136), appearance: .darkAqua,
                   to: directory.appendingPathComponent("mini-locked.png"))
        defaults.set(false, forKey: "weave.macos.app-lock")
        let first = vault.subscriptions[0].id, second = vault.subscriptions[1].id
        model.updateRouting { (settings: inout RoutingSettings) in
            settings.apps = [AppRule(path: "/Applications/Safari.app", name: "Safari", exit: .direct)]
            settings.services = ["ai": ExitChoice.auto(second), "streaming": ExitChoice.node(first, "香港 01")]
            settings.rules = [LocalRule(kind: .suffix, value: "example.com", exit: .direct),
                              LocalRule(kind: .cidr, value: "203.0.113.0/24", exit: .reject)]
        }
        for language in [WeaveLanguage.zhHans, .en, .de, .ar] {
            Localization.current = language
            model.preferences.language = language
            let pages: [(MacDestination, AnyView)] = [
                (.routes, AnyView(RoutesView())),
                (.subscriptions, AnyView(SubscriptionsView(addSubscription: {}))),
                (.diagnostics, AnyView(DiagnosticsView(active: false))),
                (.settings, AnyView(SettingsView())),
            ]
            for (destination, page) in pages {
                for appearance in language == .zhHans ? [NSAppearance.Name.aqua, .darkAqua] : [.aqua] {
                    let height: CGFloat = destination == .settings || destination == .routes ? 1500 : 720
                    try render(WeaveShell(destination: .constant(destination)) { page.padding(.top, 52) }
                        .environment(\.layoutDirection, language == .ar ? .rightToLeft : .leftToRight)
                        .environmentObject(model).environmentObject(vault),
                        size: NSSize(width: 1080, height: height), appearance: appearance,
                        to: directory.appendingPathComponent(
                            "\(destination)-\(language.rawValue)-\(appearance == .aqua ? "light" : "dark").png"))
                }
            }
        }
        Localization.current = .zhHans
        model.preferences.language = .zhHans
        defer { WeavePalette.current = .system }
        for palette in [WeavePalette.sunrise, .waterLilies, .poppy, .twilight] {
            WeavePalette.current = palette
            for appearance in palette == .twilight ? [NSAppearance.Name.aqua, .darkAqua] : [.aqua] {
                try render(WeaveShell(destination: .constant(.settings)) { SettingsView().padding(.top, 52) }
                    .environment(\.weavePage, .settings).environmentObject(model).environmentObject(vault),
                    size: NSSize(width: 1080, height: 720), appearance: appearance,
                    to: directory.appendingPathComponent("painted-settings-\(palette)-\(appearance == .aqua ? "light" : "dark").png"))
            }
        }
    }

    private struct MemoryKey: SubscriptionKeyStore {
        func loadKey(createIfMissing: Bool) throws -> SymmetricKey { SymmetricKey(size: .bits256) }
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
