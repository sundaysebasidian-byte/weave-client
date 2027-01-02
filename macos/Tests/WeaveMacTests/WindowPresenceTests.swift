import AppKit
import SwiftUI
import Testing
@testable import WeaveMac

@Suite("Background and ring") @MainActor
struct WindowPresenceTests {
    @Test func theDockIconGoesOnlyWhileTheMenuBarItemIsAWayBack() {
        #expect(WindowPresence.policy(closed: false, startingInMenu: false, menuBar: true) == .regular)
        #expect(WindowPresence.policy(closed: true, startingInMenu: false, menuBar: true) == .accessory)
        #expect(WindowPresence.policy(closed: false, startingInMenu: true, menuBar: true) == .accessory)
        #expect(WindowPresence.policy(closed: true, startingInMenu: false, menuBar: false) == .regular)
        #expect(WindowPresence.policy(closed: true, startingInMenu: true, menuBar: false) == .regular)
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
