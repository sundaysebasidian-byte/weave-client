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

    @Test func nativeDecoderProducesSamePixelsOffMainAndRejectsInvalidSizes() async throws {
        let reference = try #require(MonetArt.lilies.decode(width: 480))
        let decoder = MonetImageDecoder { request in
            #expect(!Thread.isMainThread)
            return request.art.decode(width: request.width)
        }
        let decoded = await decoder.decode(.init(art: .lilies, width: 480))
        let actual = try #require(decoded)
        #expect(actual.width == reference.width && actual.height == reference.height)
        #expect(actual.bytesPerRow == reference.bytesPerRow)
        let expectedPixels = try #require(reference.dataProvider?.data)
        let actualPixels = try #require(actual.dataProvider?.data)
        #expect((expectedPixels as Data) == (actualPixels as Data))
        let invalid: [CGFloat] = [0, -1, 2049, .infinity, .nan]
        for width in invalid {
            let invalidImage = await decoder.decode(.init(art: .lilies, width: width))
            #expect(invalidImage == nil)
        }
    }

    @Test func previewNeverMasqueradesAsFullAndReleaseCannotResurrectImage() async throws {
        let cache = MonetPresentationCache()
        let preview = try #require(MonetArt.sunrise.decode(width: 480))
        let request = MonetImageRequest(art: .sunrise, width: 1024)
        cache.seed(art: .sunrise, image: preview)
        #expect(cache.any(for: .sunrise) === preview)
        #expect(cache.exact(request) == nil)
        #expect(cache.any(for: .twilight) == nil)
        let generation = cache.generation
        let work = Task {
            await cache.resolve(request) { value in
                try? await Task.sleep(for: .milliseconds(120))
                return await MonetImageDecoder.shared.decode(value)
            }
        }
        // Bounded scheduling observation, independent of decode timing.
        for _ in 0..<100 {
            if cache.generation != generation { break }
            try? await Task.sleep(for: .milliseconds(2))
        }
        #expect(cache.generation != generation)
        cache.release()
        let staleResult = await work.value
        #expect(staleResult == nil)
        #expect(cache.any(for: .sunrise) == nil)
    }

    @Test func rapidThemeSwitchRejectsOlderImageAndPreservesNewestPixels() async throws {
        let cache = MonetPresentationCache()
        let stale = MonetImageRequest(art: .sunrise, width: 1024)
        let newest = MonetImageRequest(art: .twilight, width: 1024)
        let beginning = cache.generation
        let first = Task {
            await cache.resolve(stale) { value in
                try? await Task.sleep(for: .milliseconds(150))
                return await MonetImageDecoder.shared.decode(value)
            }
        }
        for _ in 0..<100 {
            if cache.generation != beginning { break }
            try? await Task.sleep(for: .milliseconds(2))
        }
        #expect(cache.generation != beginning)
        let loaded = await cache.resolve(newest)
        let current = try #require(loaded)
        let staleResult = await first.value
        #expect(staleResult == nil)
        #expect(cache.exact(newest) === current)
        #expect(cache.any(for: .sunrise) == nil)
        cache.release()
        #expect(cache.any(for: newest.art) == nil)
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
