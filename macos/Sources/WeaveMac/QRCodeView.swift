import CoreImage.CIFilterBuiltins
import SwiftUI

/// Only this mounted QR view may retain its last successfully generated image.
/// A share value can contain a short-lived token: never persist it, cache it
/// globally, or return the previous image when the requested UTF-8 differs.
@MainActor
final class QRCodeImageCache: ObservableObject {
    private let generate: @MainActor (String) -> NSImage?
    private var entry: (value: String, image: NSImage)?

    init(generate: @escaping @MainActor (String) -> NSImage? = { QRCodeView.generate($0) }) {
        self.generate = generate
    }

    func image(for value: String) -> NSImage? {
        // String equality alone is canonical-equivalence, not exact QR bytes.
        if let entry, entry.value.utf8.elementsEqual(value.utf8) {
            return entry.image
        }
        entry = nil
        guard let image = generate(value) else { return nil }
        entry = (value, image)
        return image
    }

    var hasImage: Bool { entry != nil }
    func clear() { entry = nil }
}

@MainActor
struct QRCodeView: View {
    let value: String
    var label = "局域网传输二维码"
    @Environment(\.pageShown) private var pageShown
    @StateObject private var cache: QRCodeImageCache

    init(value: String, label: String = "局域网传输二维码", cache: QRCodeImageCache? = nil) {
        self.value = value
        self.label = label
        _cache = StateObject(wrappedValue: cache ?? QRCodeImageCache())
    }

    var body: some View {
        Group {
            if !pageShown {
                // An opacity-hidden retained page must not regenerate QR artwork.
                Color.clear.accessibilityHidden(true)
            } else if let image = cache.image(for: value) {
                Image(nsImage: image)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .accessibilityLabel(L(label))
            } else {
                ContentUnavailableView("无法生成二维码", systemImage: "qrcode")
            }
        }
        .onChange(of: pageShown) { _, shown in
            if !shown { cache.clear() }
        }
        .onDisappear { cache.clear() }
    }

    static func generate(_ value: String) -> NSImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(value.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: .init(scaleX: 8, y: 8)) else {
            return nil
        }
        let representation = NSCIImageRep(ciImage: output)
        let image = NSImage(size: representation.size)
        image.addRepresentation(representation)
        return image
    }
}
