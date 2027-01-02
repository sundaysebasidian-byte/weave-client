import WeaveCoreRuntime
import AppKit
import CoreImage
import ImageIO
import UniformTypeIdentifiers
import Vision

enum QRCodeImporter {
    /// Every code in the picture the user picks; nil when none was picked.
    @MainActor
    static func chooseAndRead() async throws -> [String]? {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.image]
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        guard await panel.choose() == .OK, let url = panel.url else { return nil }
        return try await read(url)
    }

    /// Nothing here calls back into the caller: a closure handed to Vision from the main actor belongs to
    /// it, and Swift stops the app when Vision runs that closure on its own queue.
    nonisolated static func read(_ url: URL) async throws -> [String] {
        try await Task.detached(priority: .userInitiated) {
            defer { WindowPresence.returnFreedMemory() }
            return try autoreleasepool {
                guard let image = picture(at: url) else { throw WeaveMacError.message("无法读取二维码图片") }
                let codes = codes(in: image)
                guard !codes.isEmpty else { throw WeaveMacError.message("图片中没有识别到二维码") }
                return codes
            }
        }.value
    }

    /// What to import as one subscription. Nodes may come several to a picture, subscriptions may not.
    static func subscription(in codes: [String]) throws -> String {
        guard codes.count > 1 else { return codes.first ?? "" }
        let nodes = codes.filter { (try? DirectSubscriptionImporter.inlinePayload(from: $0)) != nil }
        guard nodes.count == codes.count else { throw WeaveMacError.message("图片里有多个二维码，请只保留要导入的那一个") }
        return nodes.joined(separator: "\n")
    }

    /// The link another device shows for a transfer.
    static func transferLink(in codes: [String]) throws -> String {
        guard let link = codes.first(where: { (try? TransferLink.parse($0)) != nil }) else {
            throw WeaveMacError.message("这不是互传二维码。订阅和节点的二维码请在“订阅”页添加")
        }
        return link
    }

    // MARK: Reading

    private static let largest = 4096

    private static func picture(at url: URL) -> CGImage? {
        if let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
           // A bounded size, as a camera picture would take hundreds of megabytes.
           let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
               kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: largest,
               kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true,
           ] as [CFString: Any] as CFDictionary) { return image }
        // Drawings such as SVG have no pixels of their own.
        guard let drawing = NSImage(contentsOf: url), drawing.size.width > 0, drawing.size.height > 0 else { return nil }
        let scale = 1024 / max(drawing.size.width, drawing.size.height)
        var frame = CGRect(x: 0, y: 0, width: drawing.size.width * scale, height: drawing.size.height * scale)
        return drawing.cgImage(forProposedRect: &frame, context: nil, hints: nil)
    }

    /// Tries the picture as it is first, then light codes on a dark ground, then other sizes: a code
    /// that fills a large picture is easier to find in a small one.
    static func codes(in image: CGImage) -> [String] {
        let side = max(image.width, image.height)
        for limit in [2048] + (side > 2048 ? [largest] : []) + (side > 640 ? [640] : []) {
            for inverted in [false, true] {
                guard let page = page(image, side: limit, inverted: inverted) else { continue }
                let found = withVision(page)
                if !found.isEmpty { return found }
                let others = withCoreImage(page)
                if !others.isEmpty { return others }
            }
        }
        return []
    }

    /// The picture in grey on paper with a margin. Transparent grounds count as paper, tiny codes are
    /// enlarged without blur, and a code cut to its edge gets the quiet zone readers look for.
    private static func page(_ image: CGImage, side limit: Int, inverted: Bool) -> CGImage? {
        let side = CGFloat(max(image.width, image.height))
        guard side > 0 else { return nil }
        var scale = min(1, CGFloat(limit) / side)
        if side < 512 { scale = (512 / side).rounded(.up) }
        let size = CGSize(width: max(1, (CGFloat(image.width) * scale).rounded()), height: max(1, (CGFloat(image.height) * scale).rounded()))
        let margin = (max(size.width, size.height) / 12).rounded(.up)
        let frame = CGRect(x: 0, y: 0, width: size.width + 2 * margin, height: size.height + 2 * margin)
        guard let context = CGContext(data: nil, width: Int(frame.width), height: Int(frame.height), bitsPerComponent: 8, bytesPerRow: 0,
                                      space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
        context.setFillColor(gray: inverted ? 0 : 1, alpha: 1)
        context.fill(frame)
        context.interpolationQuality = scale > 1 ? .none : .high
        context.draw(image, in: CGRect(origin: CGPoint(x: margin, y: margin), size: size))
        if inverted {
            context.setBlendMode(.difference)
            context.setFillColor(gray: 1, alpha: 1)
            context.fill(frame)
        }
        return context.makeImage()
    }

    private static func withVision(_ image: CGImage) -> [String] {
        let request = VNDetectBarcodesRequest()
        request.symbologies = [.qr]
        // A machine without the model Vision wants still has Core Image.
        guard (try? VNImageRequestHandler(cgImage: image).perform([request])) != nil else { return [] }
        return unique((request.results ?? []).compactMap(\.payloadStringValue))
    }

    private static func withCoreImage(_ image: CGImage) -> [String] {
        let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh])
        return unique((detector?.features(in: CIImage(cgImage: image)) ?? []).compactMap { ($0 as? CIQRCodeFeature)?.messageString })
    }

    private static func unique(_ codes: [String]) -> [String] {
        var seen = Set<String>()
        return codes.filter { !$0.isEmpty && seen.insert($0).inserted }
    }
}

extension NSOpenPanel {
    /// Runs the panel from the run loop. Inside a task it would hold the main queue, and with it every
    /// state change of the connection, until the panel closes.
    func choose() async -> NSApplication.ModalResponse {
        await withCheckedContinuation { continuation in
            RunLoop.main.perform(inModes: [.common]) {
                MainActor.assumeIsolated { continuation.resume(returning: self.runModal()) }
            }
        }
    }
}
