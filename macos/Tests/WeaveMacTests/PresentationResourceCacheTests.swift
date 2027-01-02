import AppKit
import SwiftUI
import Testing
@testable import WeaveMac

@MainActor
struct PresentationResourceCacheTests {
    @Test func semanticPaletteReusesIdentityAndResolvesEveryOriginalRole() throws {
        for palette in WeavePalette.allCases {
            for role in WeaveColorRole.allCases {
                let color = WeaveDynamicColors.color(for: palette, role: role)
                #expect(color === WeaveDynamicColors.color(for: palette, role: role))
                for dark in [false, true] {
                    let appearance = try #require(NSAppearance(named: dark ? .darkAqua : .aqua))
                    let expected = palette.colors(dark: dark)[keyPath: role.key]
                    var resolved: NSColor?
                    appearance.performAsCurrentDrawingAppearance {
                        resolved = color.usingColorSpace(.sRGB)
                    }
                    let actual = try #require(resolved)
                    #expect(abs(actual.redComponent - CGFloat(expected >> 16 & 0xFF) / 255) < 0.0001)
                    #expect(abs(actual.greenComponent - CGFloat(expected >> 8 & 0xFF) / 255) < 0.0001)
                    #expect(abs(actual.blueComponent - CGFloat(expected & 0xFF) / 255) < 0.0001)
                    #expect(actual.alphaComponent == 1)
                }
            }
        }
    }

    @Test func appIconsReuseOneImageAndDiscardBoundedLruAndHiddenPageContents() {
        var loaded: [String] = []
        let cache = ApplicationRuleIconCache { path in
            loaded.append(path)
            return NSImage(size: NSSize(width: 24, height: 24))
        }
        let first = cache.image(for: "synthetic-app-0")
        for i in 1..<32 { _ = cache.image(for: "synthetic-app-\(i)") }
        #expect(loaded.count == 32 && cache.count == 32)
        for _ in 0..<100 { #expect(cache.image(for: "synthetic-app-0") === first) }
        #expect(loaded.count == 32)
        _ = cache.image(for: "synthetic-app-32")
        #expect(cache.count == 32 && cache.image(for: "synthetic-app-0") === first)
        #expect(loaded.count == 33)
        _ = cache.image(for: "synthetic-app-1")
        #expect(loaded.count == 34 && cache.count == 32)
        cache.clear()
        #expect(cache.count == 0)
        #expect(cache.image(for: "synthetic-app-0") !== first)
        #expect(loaded.count == 35 && cache.count == 1)
    }

    /// Kept small, and still as large in its row as the icon itself.
    @Test func aSmallIconFillsItsFrame() throws {
        let icon = ApplicationRuleIconCache.small("/System/Library/CoreServices/Finder.app")
        #expect(icon.size == NSSize(width: 26, height: 26) && icon.representations.count == 1)
        let bitmap = try #require(icon.representations.first as? NSBitmapImageRep)
        #expect(bitmap.pixelsWide == 52 && bitmap.pixelsHigh == 52)
        func inked(_ columns: Range<Int>, _ rows: Range<Int>) -> Bool {
            columns.contains { x in rows.contains { y in (bitmap.colorAt(x: x, y: y)?.alphaComponent ?? 0) > 0.5 } }
        }
        #expect(inked(0..<26, 0..<26) && inked(26..<52, 0..<26) && inked(0..<26, 26..<52) && inked(26..<52, 26..<52))
    }
}
