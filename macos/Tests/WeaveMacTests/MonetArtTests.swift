import CoreGraphics
import Foundation
import Testing
@testable import WeaveMac

@Suite("Painted themes") @MainActor
struct MonetArtTests {
    nonisolated private static let arts: [MonetArt] = [.sunrise, .lilies, .poppy, .twilight]

    /// Text sits straight on the painting, so 95% of the strokes behind it must leave it readable.
    @Test(arguments: arts, [false, true])
    func textStaysReadableOnThePainting(art: MonetArt, dark: Bool) throws {
        let image = try #require(art.decode(width: 1024))
        #expect(image.width == 1024 && image.height == 640)
        let ink = dark ? MonetArt.nightInk : art.ink
        // The status on the home page, then a title in a page header, beside the rail.
        let status = try contrast(image, rows: 38..<172, columns: 200..<680, ink: ink, art: art, dark: dark, home: true)
        #expect(status >= 4.5, "home \(art) \(status)")
        let top = Int(640 * art.headerTop)
        let title = try contrast(image, rows: top + 46..<top + 95, columns: 200..<640, ink: ink, art: art, dark: dark, home: false)
        #expect(title >= 2.95, "header \(art) \(title)")
    }

    @Test func decodedCanvasCoversBackingPixelsAndTallCrops() throws {
        let size = CGSize(width: 1024, height: 674)
        let small = MonetArt.decodeWidth(size: size, scale: 1)
        #expect(small == 1152)
        #expect(MonetArt.decodeWidth(size: size, scale: 2) == 2048)
        #expect(MonetArt.decodeWidth(size: CGSize(width: 900, height: 900), scale: 1) == 1536)
        defer { MonetArt.release() }
        for art in Self.arts {
            let image = try #require(art.image(width: small))
            #expect(image.width == 1152 && image.height == 720)
            #expect(art.image()?.width == 2048)
        }
    }

    @Test func everyThemeWithAPaintingHasOne() {
        #expect(WeavePalette.allCases.compactMap(\.art) == Self.arts)
        for art in Self.arts { #expect(art.image() != nil) }
        MonetArt.release()
    }

    private func contrast(_ image: CGImage, rows: Range<Int>, columns: Range<Int>, ink: UInt32, art: MonetArt,
                          dark: Bool, home: Bool) throws -> Double {
        var pixels = [UInt8](repeating: 0, count: image.width * image.height * 4)
        try pixels.withUnsafeMutableBytes { buffer in
            let context = try #require(CGContext(
                data: buffer.baseAddress, width: image.width, height: image.height, bitsPerComponent: 8,
                bytesPerRow: image.width * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
            context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        }
        let shade = art.shade(dark: dark, home: home), glaze = channels(art.glaze(dark: dark))
        let dim = dark ? 1 - MonetArt.nightShade : 1
        let text = luminance(channels(ink))
        var ratios: [Double] = []
        for y in rows {
            for x in columns {
                let start = (y * image.width + x) * 4
                let mixed = (0..<3).map { Double(pixels[start + $0]) / 255 * dim * (1 - shade) + glaze[$0] * shade }
                let behind = luminance(mixed)
                ratios.append((max(behind, text) + 0.05) / (min(behind, text) + 0.05))
            }
        }
        ratios.sort()
        return ratios[ratios.count / 20]
    }

    private func channels(_ color: UInt32) -> [Double] { [16, 8, 0].map { Double(color >> UInt32($0) & 0xFF) / 255 } }

    private func luminance(_ color: [Double]) -> Double {
        let linear = color.map { $0 <= 0.04045 ? $0 / 12.92 : pow(($0 + 0.055) / 1.055, 2.4) }
        return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2]
    }
}
