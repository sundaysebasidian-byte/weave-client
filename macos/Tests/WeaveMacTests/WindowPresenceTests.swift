import AppKit
import SwiftUI
import Testing
@testable import WeaveMac

@Suite("Background and ring", .serialized) @MainActor
struct WindowPresenceTests {
    @Test func theDockIconGoesOnlyWhileTheMenuBarItemIsAWayBack() {
        #expect(WindowPresence.policy(closed: false, startingInMenu: false, menuBar: true) == .regular)
        #expect(WindowPresence.policy(closed: true, startingInMenu: false, menuBar: true) == .accessory)
        #expect(WindowPresence.policy(closed: false, startingInMenu: true, menuBar: true) == .accessory)
        #expect(WindowPresence.policy(closed: true, startingInMenu: false, menuBar: false) == .regular)
        #expect(WindowPresence.policy(closed: true, startingInMenu: true, menuBar: false) == .regular)
    }

    /// The real NSWindow will-close notification must retire the old pending
    /// allocator pass when the same window is re-presented. Count the exact
    /// callback instead of timing or forcing the production allocator.
    @Test func nativeCloseOpenCoalescesReliefForOnlyTheClosedResidence() async throws {
        _ = NSApplication.shared
        var reliefs = 0
        var artworkReleases = 0
        let presence = WindowPresence(closeReliefDelay: .milliseconds(60),
            closeReliefAction: { reliefs += 1 },
            closeArtworkAction: { artworkReleases += 1 })
        let window = NSWindow(contentRect: NSRect(x: 60, y: 60, width: 320, height: 180),
                              styleMask: [.titled, .closable], backing: .buffered, defer: false)
        window.isReleasedWhenClosed = false
        let probe = WeaveWindowChrome.Probe(frame: NSRect(x: 0, y: 0, width: 320, height: 180))
        probe.presence = presence
        window.contentView = probe
        presence.openWith { [weak window] in window?.orderFrontRegardless() }
        defer {
            window.contentView = nil
            window.orderOut(nil)
            window.close()
        }

        window.orderFrontRegardless()
        #expect(window.isVisible && !presence.closed)
        window.close()
        #expect(presence.closed && artworkReleases == 1)
        presence.open()
        #expect(window.isVisible && !presence.closed)
        try await Task.sleep(for: .milliseconds(150))
        #expect(reliefs == 0)

        // A genuine close followed by visibility restoration without calling
        // open() also cancels the old close task (native occlusion callback path).
        window.close()
        #expect(presence.closed && artworkReleases == 2)
        window.orderFrontRegardless()
        presence.shown(true)
        try await Task.sleep(for: .milliseconds(150))
        #expect(reliefs == 0 && !presence.closed && window.isVisible)

        window.close()
        #expect(presence.closed && artworkReleases == 3)
        presence.close() // duplicated close signal within the same residence
        presence.close()
        #expect(artworkReleases == 3)
        // The system reports what could be seen a little late; that must not count as open again.
        NotificationCenter.default.post(name: NSWindow.didChangeOcclusionStateNotification, object: window)
        #expect(presence.closed)
        for _ in 0..<30 where reliefs == 0 { try await Task.sleep(for: .milliseconds(20)) }
        #expect(reliefs == 1 && presence.closed)
        try await Task.sleep(for: .milliseconds(150))
        #expect(reliefs == 1)
        presence.open()
        #expect(window.isVisible && !presence.closed)
        try await Task.sleep(for: .milliseconds(150))
        #expect(reliefs == 1)
        print("WEAVE_WINDOW_RELIEF_NATIVE quickReopen=0 visibilityRestore=0 duplicateClose=coalesced sustainedClose=1 lateReopen=1 artReleases=\(artworkReleases)")
    }

    /// Connected, the ring has to be whole and even all the way round, in every appearance.
    @Test func theConnectedRingHasNoGap() throws {
        let prior = WeavePalette.current
        defer { WeavePalette.current = prior }
        for palette in WeavePalette.allCases {
            WeavePalette.current = palette
            for scheme in [ColorScheme.light, .dark] {
                let woven = try strengths(.woven, scheme)
                let low = try #require(woven.min()), high = try #require(woven.max())
                #expect(low > 0.06, "\(palette) \(scheme) \(low)")
                #expect(high - low < 0.06, "\(palette) \(scheme) \(low) \(high)")
                #expect(try strengths(.idle, scheme).max() ?? 1 < 0.01)
                #expect(try strengths(.frayed, scheme).max() ?? 1 < 0.01)
            }
        }
    }

    /// How far the ring stands out from the paper under it, at every second degree.
    private func strengths(_ stage: WeaveStage, _ scheme: ColorScheme) throws -> [CGFloat] {
        let side = PowerRing.diameter + 12, scale: CGFloat = 2
        let paper = WeavePalette.current.colors(dark: scheme == .dark).paper
        let renderer = ImageRenderer(content: PowerRing(stage: stage, active: false).frame(width: side, height: side)
            .background(Color(hex: paper)).environment(\.colorScheme, scheme))
        renderer.scale = scale
        let bitmap = NSBitmapImageRep(cgImage: try #require(renderer.cgImage))
        func color(_ x: CGFloat, _ y: CGFloat) -> NSColor? { bitmap.colorAt(x: Int(x), y: Int(y))?.usingColorSpace(.sRGB) }
        let ground = try #require(color(1, 1))
        return try stride(from: CGFloat(0), to: 360, by: 2).map { degree in
            let angle: CGFloat = degree * .pi / 180, radius = PowerRing.diameter / 2
            let x: CGFloat = (side / 2 + radius * cos(angle)) * scale, y: CGFloat = (side / 2 + radius * sin(angle)) * scale
            let pixel = try #require(color(x, y))
            return max(abs(pixel.redComponent - ground.redComponent), abs(pixel.greenComponent - ground.greenComponent),
                       abs(pixel.blueComponent - ground.blueComponent))
        }
    }
}
