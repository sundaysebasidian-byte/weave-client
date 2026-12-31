import AppKit
import SwiftUI

/// The four painted appearances (Android's MonetArt.kt), with canvases painted for a wide window.
/// Ink and glaze belong to the painting only; paper surfaces keep the palette's colours.
enum MonetArt: String {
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
    @MainActor private static var shown: (art: MonetArt, image: CGImage)?

    // Cover the actual backing pixels (including a tall window's side crop).
    // Bucket the target so live resize does not re-decode for every point.
    static func decodeWidth(size: CGSize, scale: CGFloat) -> CGFloat {
        let required = max(size.width, size.height * canvas.width / canvas.height) * scale
        return min(canvas.width, max(1024, (required / 128).rounded(.up) * 128))
    }

    /// Keep one image. A single spare size step avoids thrashing around a boundary.
    @MainActor func image(width: CGFloat = MonetArt.canvas.width) -> CGImage? {
        if let shown = Self.shown, shown.art == self,
           CGFloat(shown.image.width) >= width, CGFloat(shown.image.width) <= width + 128 { return shown.image }
        Self.shown = nil
        guard let image = decode(width: width) else { return nil }
        Self.shown = (self, image)
        return image
    }

    @MainActor static func release() { shown = nil }

    func decode(width: CGFloat) -> CGImage? {
        guard let url = WeaveResources.url("paintings/\(rawValue).webp"),
              let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
        return CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: width,
            kCGImageSourceShouldCacheImmediately: true,
        ] as [CFString: Any] as CFDictionary)
    }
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
        return Color(nsColor: NSColor(name: "WeaveCanvasInk" + art.rawValue) { appearance in
            let dark = appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
            return NSColor(Color(hex: dark ? MonetArt.nightInk : art.ink))
        })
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

    var body: some View {
        GeometryReader { geometry in
            ZStack(alignment: .top) {
                Color.weaveCanvas
                if let image = art.image(width: MonetArt.decodeWidth(size: geometry.size, scale: displayScale)) {
                    if page == .connection {
                        painting(image, size: geometry.size)
                    } else if header.offset(page) < MonetHeader.height {
                        strip(image, width: geometry.size.width).offset(y: -header.offset(page))
                    }
                }
            }
            .frame(width: geometry.size.width, height: geometry.size.height, alignment: .top)
            .clipped()
        }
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
private struct WeavePageKey: EnvironmentKey { static let defaultValue: MacDestination? = nil }

extension EnvironmentValues {
    /// Controls resting directly on a painting need an opaque background.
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
