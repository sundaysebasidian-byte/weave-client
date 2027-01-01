import AppKit
import SwiftUI

/// The four painted appearances (Android's MonetArt.kt), with canvases painted for a wide window.
/// Ink and glaze belong to the painting only; paper surfaces keep the palette's colours.
enum MonetArt: String, CaseIterable, Hashable, Sendable {
    case sunrise, lilies, poppy, twilight

    var ink: UInt32 {
        switch self {
        case .sunrise: 0xFFF8EC
        case .lilies: 0xFFFDF6
        case .poppy: 0x4A4256
        case .twilight: 0xFFF6E4
        }
    }

    static let nightInk: UInt32 = 0xF4EDE2

    func glaze(dark: Bool) -> UInt32 {
        switch self {
        case .sunrise: 0x172C45
        case .lilies: 0x143A40
        // The pale sky needs a violet shade at night even after the painting is dimmed.
        case .poppy: dark ? 0x201A26 : 0xFFF9F0
        case .twilight: 0x22264E
        }
    }

    /// The light that travels along the stroke, taken from the painting.
    var glint: UInt32 {
        switch self {
        case .sunrise: 0xF58A4E
        case .lilies: 0xF0A0B4
        case .poppy: 0xDE4630
        case .twilight: 0xF7B878
        }
    }

    /// How much glaze keeps 95% of the brush strokes behind the ink readable: 4.5:1 behind the home
    /// status, 3:1 behind a page title. MonetArtTests measures these against the canvases.
    func shade(dark: Bool, home: Bool) -> Double {
        switch (self, dark) {
        case (.sunrise, false): home ? 0.52 : 0.38
        case (.lilies, false): home ? 0.51 : 0.34
        case (.poppy, false): home ? 0.05 : 0.32
        case (.twilight, false): home ? 0.43 : 0.37
        case (.poppy, true): home ? 0.16 : 0.04
        default: 0
        }
    }

    static let nightShade = 0.5

    /// Where on the canvas a page header is cut from, as a fraction of its height.
    var headerTop: CGFloat {
        switch self {
        case .sunrise: 0.24
        case .lilies: 0.20
        case .poppy: 0.27
        case .twilight: 0.30
        }
    }

    /// Where the theme picker's small picture is centred.
    var previewCentre: CGFloat {
        switch self {
        case .sunrise: 0.46
        case .lilies: 0.62
        case .poppy: 0.68
        case .twilight: 0.52
        }
    }

    static let canvas = CGSize(width: 2048, height: 1280)
    @MainActor private static let presentation = MonetPresentationCache()
    @MainActor private static var previews: [MonetArt: CGImage] = [:]
    @MainActor private static var previewGeneration: UInt64 = 0

    // Cover the actual backing pixels (including a tall window's side crop).
    // Bucket the target so live resize does not re-decode for every point.
    static func decodeWidth(size: CGSize, scale: CGFloat) -> CGFloat {
        let required = max(size.width, size.height * canvas.width / canvas.height) * scale
        return min(canvas.width, max(1024, (required / 128).rounded(.up) * 128))
    }

    /// The synchronous entry is retained for exact bitmap/contrast testing.
    /// Interactive views never invoke it while laying out a frame.
    @MainActor func image(width: CGFloat = MonetArt.canvas.width) -> CGImage? {
        let request = MonetImageRequest(art: self, width: width)
        if let existing = Self.presentation.exact(request) { return existing }
        guard let image = decode(width: width) else { return nil }
        Self.presentation.seed(art: self, image: image)
        return image
    }

    @MainActor func currentPresentationImage() -> CGImage? { Self.presentation.any(for: self) }

    @MainActor func presentationImage(width: CGFloat) async -> CGImage? {
        await Self.presentation.resolve(.init(art: self, width: width))
    }

    @MainActor func currentPreviewImage() -> CGImage? { Self.previews[self] }

    @MainActor func previewImage() async -> CGImage? {
        if let existing = currentPreviewImage() { return existing }
        let generation = Self.previewGeneration
        let request = MonetImageRequest(art: self, width: 480)
        guard let value = await MonetImageDecoder.shared.decode(request),
              !Task.isCancelled, generation == Self.previewGeneration else { return nil }
        Self.previews[self] = value
        return value
    }

    /// On selecting an already visible card, paint the same low-res art
    /// immediately while the full-resolution image is decoded off the UI actor.
    @MainActor func seedVisiblePreview() {
        if let image = Self.previews[self] { Self.presentation.seed(art: self, image: image) }
    }

    @MainActor static func releasePreviews() {
        previewGeneration &+= 1
        previews.removeAll(keepingCapacity: false)
    }

    @MainActor static func release() {
        presentation.release()
        releasePreviews()
    }

    func decode(width: CGFloat) -> CGImage? {
        guard let url = WeaveResources.url("paintings/\(rawValue).webp"),
              let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
        return CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: width,
            kCGImageSourceShouldCacheImmediately: true,
        ] as [CFString: Any] as CFDictionary)
    }
}

/// CoreGraphics images are immutable Sendable values. Requests are bounded to
/// the original backing-pixel sizes and decoded one at a time off the UI actor.
struct MonetImageRequest: Hashable, Sendable {
    let art: MonetArt
    let width: CGFloat
}

actor MonetImageDecoder {
    static let shared = MonetImageDecoder()
    private let decodePixels: @Sendable (MonetImageRequest) -> CGImage?

    init(decodePixels: @escaping @Sendable (MonetImageRequest) -> CGImage? = { $0.art.decode(width: $0.width) }) {
        self.decodePixels = decodePixels
    }

    func decode(_ request: MonetImageRequest) -> CGImage? {
        guard !Task.isCancelled, request.width.isFinite, (1...MonetArt.canvas.width).contains(request.width) else { return nil }
        return autoreleasepool { decodePixels(request) }
    }
}

@MainActor
final class MonetPresentationCache {
    private var shown: (art: MonetArt, image: CGImage)?
    private(set) var generation: UInt64 = 0

    func any(for art: MonetArt) -> CGImage? {
        guard shown?.art == art else { return nil }
        return shown?.image
    }

    func exact(_ request: MonetImageRequest) -> CGImage? {
        guard let image = any(for: request.art),
              CGFloat(image.width) >= request.width, CGFloat(image.width) <= request.width + 128 else { return nil }
        return image
    }

    func seed(art: MonetArt, image: CGImage) {
        generation &+= 1
        shown = (art, image)
    }

    func release() {
        generation &+= 1
        shown = nil
    }

    func resolve(_ request: MonetImageRequest,
                 load: @Sendable (MonetImageRequest) async -> CGImage? = { await MonetImageDecoder.shared.decode($0) }) async -> CGImage? {
        generation &+= 1
        let owner = generation
        if let existing = exact(request) { return existing }
        // Do not keep the previous palette's full image alive while decoding
        // a new one. A preview of the current palette can remain visible.
        if shown?.art != request.art { shown = nil }
        guard let image = await load(request), !Task.isCancelled, owner == generation else { return nil }
        shown = (request.art, image)
        return image
    }
}

private enum MonetCanvasInk {
    static let colors: [MonetArt: NSColor] = Dictionary(uniqueKeysWithValues: MonetArt.allCases.map { art in
        let light = NSColor(srgbRed: CGFloat(art.ink >> 16 & 255) / 255, green: CGFloat(art.ink >> 8 & 255) / 255,
                            blue: CGFloat(art.ink & 255) / 255, alpha: 1)
        let night = MonetArt.nightInk
        let dark = NSColor(srgbRed: CGFloat(night >> 16 & 255) / 255, green: CGFloat(night >> 8 & 255) / 255,
                           blue: CGFloat(night & 255) / 255, alpha: 1)
        return (art, NSColor(name: "WeaveCanvasInk" + art.rawValue) { appearance in
            appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? dark : light
        })
    })
}

extension WeavePalette {
    var art: MonetArt? {
        switch self {
        case .sunrise: .sunrise
        case .waterLilies: .lilies
        case .poppy: .poppy
        case .twilight: .twilight
        default: nil
        }
    }
}

extension Color {
    /// Text and lines that sit directly on a painting, or the usual ink without one.
    static var weaveCanvasInk: Color {
        guard let art = WeavePalette.current.art else { return .weaveInk }
        return Color(nsColor: MonetCanvasInk.colors[art]!)
    }
}

/// How far each page has scrolled; its painted header leaves with the title.
@MainActor
final class MonetHeader: ObservableObject {
    static let shared = MonetHeader()
    @Published private var offsets: [MacDestination: CGFloat] = [:]

    static let height: CGFloat = 146

    func offset(_ page: MacDestination) -> CGFloat { offsets[page] ?? 0 }

    func scrolled(_ page: MacDestination, to value: CGFloat) {
        let next = min(Self.height, max(0, value))
        if next != offset(page) { offsets[page] = next }
    }
}

/// Behind the whole window: the painting on the home page, a strip of it above the other pages.
struct MonetBackdrop: View {
    let art: MonetArt
    let page: MacDestination
    @Environment(\.colorScheme) private var scheme
    @Environment(\.layoutDirection) private var direction
    @Environment(\.displayScale) private var displayScale
    @ObservedObject private var header = MonetHeader.shared
    @State private var loaded: (art: MonetArt, image: CGImage)?

    var body: some View {
        GeometryReader { geometry in
            let request = MonetImageRequest(art: art, width: MonetArt.decodeWidth(size: geometry.size, scale: displayScale))
            let image = loaded?.art == art ? loaded?.image : art.currentPresentationImage()
            ZStack(alignment: .top) {
                Color.weaveCanvas
                if let image {
                    if page == .connection {
                        painting(image, size: geometry.size)
                    } else if header.offset(page) < MonetHeader.height {
                        strip(image, width: geometry.size.width).offset(y: -header.offset(page))
                    }
                } else if page == .connection {
                    // First cold painted launch must retain contrast during the
                    // short asynchronous decode, not display a pale background
                    // behind white artwork ink.
                    Color(hex: art.glaze(dark: dark))
                } else if header.offset(page) < MonetHeader.height {
                    Color(hex: art.glaze(dark: dark))
                        .frame(height: MonetHeader.height)
                        .offset(y: -header.offset(page))
                }
            }
            .frame(width: geometry.size.width, height: geometry.size.height, alignment: .top)
            .clipped()
            .task(id: request) {
                if loaded?.art != art { loaded = nil }
                if let next = await art.presentationImage(width: request.width), !Task.isCancelled {
                    loaded = (art, next)
                }
            }
        }
        .onDisappear { loaded = nil }
        .accessibilityHidden(true)
        .allowsHitTesting(false)
    }

    private var dark: Bool { scheme == .dark }

    private func painting(_ image: CGImage, size: CGSize) -> some View {
        let shade = Color(hex: art.glaze(dark: dark)).opacity(art.shade(dark: dark, home: true))
        return Image(decorative: image, scale: 1)
            .resizable()
            .interpolation(.high)
            .aspectRatio(contentMode: .fill)
            .frame(width: size.width, height: size.height, alignment: .top)
            .clipped()
            .overlay(Color.black.opacity(dark ? MonetArt.nightShade : 0))
            .overlay {
                // Only the corner with the status needs the glaze; the rest keeps its colours.
                LinearGradient(stops: [.init(color: shade, location: 0), .init(color: shade, location: 0.26),
                                       .init(color: shade.opacity(0.65), location: 0.5), .init(color: shade.opacity(0), location: 0.7)], startPoint: .top, endPoint: .bottom)
                    .mask(LinearGradient(stops: [.init(color: .black, location: 0.45), .init(color: .black.opacity(0.75), location: 0.9)],
                                         startPoint: direction == .rightToLeft ? .trailing : .leading,
                                         endPoint: direction == .rightToLeft ? .leading : .trailing))
            }
    }

    private func strip(_ image: CGImage, width: CGFloat) -> some View {
        let height = max(width / MonetArt.canvas.width * MonetArt.canvas.height, MonetHeader.height)
        let top = min(height * art.headerTop, height - MonetHeader.height)
        let canvas = Color.weaveCanvas
        return Image(decorative: image, scale: 1)
            .resizable()
            .interpolation(.high)
            .frame(width: width, height: height)
            .offset(y: -top)
            .frame(width: width, height: MonetHeader.height, alignment: .top)
            .clipped()
            .overlay(Color.black.opacity(dark ? MonetArt.nightShade : 0))
            .overlay(Color(hex: art.glaze(dark: dark)).opacity(art.shade(dark: dark, home: false)))
            .overlay(LinearGradient(stops: [.init(color: canvas.opacity(0), location: 0.66), .init(color: canvas.opacity(0.16), location: 0.745),
                                            .init(color: canvas.opacity(0.84), location: 0.915), .init(color: canvas, location: 1)],
                                    startPoint: .top, endPoint: .bottom))
    }
}

/// Tells the painted header how far the page has scrolled. Without a painting it adds nothing.
struct MonetHeaderTracking: ViewModifier {
    static let space = "weave.page"
    @Environment(\.weavePage) private var page

    func body(content: Content) -> some View {
        if let page, WeavePalette.current.art != nil {
            content
                .background(GeometryReader { geometry in
                    Color.clear.preference(key: ScrollKey.self, value: -geometry.frame(in: .named(Self.space)).minY)
                })
                .onPreferenceChange(ScrollKey.self) { value in
                    Task { @MainActor in MonetHeader.shared.scrolled(page, to: value) }
                }
        } else {
            content
        }
    }
}

private struct ScrollKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = nextValue() }
}

private struct OnPaintingKey: EnvironmentKey { static let defaultValue = false }
private struct PageShownKey: EnvironmentKey { static let defaultValue = true }
private struct WeavePageKey: EnvironmentKey { static let defaultValue: MacDestination? = nil }

extension EnvironmentValues {
    /// False for a page kept behind another one, or in a window nobody can see.
    var pageShown: Bool {
        get { self[PageShownKey.self] }
        set { self[PageShownKey.self] = newValue }
    }

    /// Controls resting directly on a painting or the page, not on a card, need a background of paper.
    var onPainting: Bool {
        get { self[OnPaintingKey.self] }
        set { self[OnPaintingKey.self] = newValue }
    }

    /// The page a view belongs to.
    var weavePage: MacDestination? {
        get { self[WeavePageKey.self] }
        set { self[WeavePageKey.self] = newValue }
    }
}
