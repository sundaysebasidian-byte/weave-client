import AppKit
import CoreGraphics
import SwiftUI

/// Static palette cards share one original vector description. The on-screen
/// ordinary path draws into a small CPU bitmap; the existing Canvas path is
/// retained for unusual geometry/live resize and as the native visual reference.
struct PaletteInkTone {
    let hex: UInt32
    let alpha: CGFloat

    init(hex: UInt32, alpha: CGFloat = 1) {
        self.hex = hex
        self.alpha = alpha
    }

    func opacity(_ amount: Double) -> Self { Self(hex: hex, alpha: alpha * CGFloat(amount)) }
    var color: Color { Color(hex: hex).opacity(Double(alpha)) }
    var components: [CGFloat] {
        [CGFloat(hex >> 16 & 255) / 255, CGFloat(hex >> 8 & 255) / 255, CGFloat(hex & 255) / 255, alpha]
    }
}

struct PaletteInkGradient {
    struct Stop {
        let color: PaletteInkTone
        let location: CGFloat
    }
    let stops: [Stop]

    init(stops: [Stop]) { self.stops = stops }
    init(colors: [PaletteInkTone]) {
        let span = max(1, colors.count - 1)
        stops = colors.enumerated().map { Stop(color: $0.element, location: CGFloat($0.offset) / CGFloat(span)) }
    }

    var vector: Gradient { Gradient(stops: stops.map { .init(color: $0.color.color, location: $0.location) }) }
}

enum PaletteInkShade {
    case color(PaletteInkTone)
    case linearGradient(PaletteInkGradient, startPoint: CGPoint, endPoint: CGPoint)
    case radialGradient(PaletteInkGradient, center: CGPoint, startRadius: CGFloat, endRadius: CGFloat)

    var vector: GraphicsContext.Shading {
        switch self {
        case let .color(tone): .color(tone.color)
        case let .linearGradient(gradient, start, end): .linearGradient(gradient.vector, startPoint: start, endPoint: end)
        case let .radialGradient(gradient, center, start, end): .radialGradient(gradient.vector, center: center, startRadius: start, endRadius: end)
        }
    }
}

/// Failure to create a small exact bitmap never removes the artwork: the
/// caller displays its original Canvas instead.
final class PaletteBitmapDrawing {
    let context: CGContext
    let colorSpace: CGColorSpace
    var failed = false

    init(context: CGContext, colorSpace: CGColorSpace) {
        self.context = context
        self.colorSpace = colorSpace
    }

    func gradient(_ value: PaletteInkGradient) -> CGGradient? {
        let components = value.stops.flatMap { $0.color.components }
        let locations = value.stops.map(\.location)
        let gradient = CGGradient(colorSpace: colorSpace, colorComponents: components,
                                  locations: locations, count: locations.count)
        if gradient == nil { failed = true }
        return gradient
    }
}

/// Value transforms deliberately match GraphicsContext copy semantics. The
/// bitmap backend saves/restores CGContext state for each path; copied orbit,
/// thread and rotated paths cannot accidentally transform later drawing.
struct PaletteInkSurface {
    private enum Target {
        case vector(GraphicsContext)
        case raster(PaletteBitmapDrawing, CGAffineTransform)
    }
    private var target: Target

    init(_ context: GraphicsContext) { target = .vector(context) }
    init(_ drawing: PaletteBitmapDrawing) { target = .raster(drawing, .identity) }

    mutating func translateBy(x: CGFloat, y: CGFloat) {
        switch target {
        case .vector(var context): context.translateBy(x: x, y: y); target = .vector(context)
        case let .raster(drawing, transform): target = .raster(drawing, transform.translatedBy(x: x, y: y))
        }
    }

    mutating func scaleBy(x: CGFloat, y: CGFloat) {
        switch target {
        case .vector(var context): context.scaleBy(x: x, y: y); target = .vector(context)
        case let .raster(drawing, transform): target = .raster(drawing, transform.scaledBy(x: x, y: y))
        }
    }

    mutating func rotate(by angle: Angle) {
        switch target {
        case .vector(var context): context.rotate(by: angle); target = .vector(context)
        case let .raster(drawing, transform): target = .raster(drawing, transform.rotated(by: CGFloat(angle.radians)))
        }
    }

    func fill(_ path: Path, with shade: PaletteInkShade) {
        switch target {
        case let .vector(context): context.fill(path, with: shade.vector)
        case let .raster(drawing, transform): raster(path, shade, lineWidth: nil, drawing: drawing, transform: transform)
        }
    }

    func stroke(_ path: Path, with shade: PaletteInkShade, lineWidth: CGFloat) {
        switch target {
        case let .vector(context): context.stroke(path, with: shade.vector, lineWidth: lineWidth)
        case let .raster(drawing, transform): raster(path, shade, lineWidth: lineWidth, drawing: drawing, transform: transform)
        }
    }

    private func raster(_ path: Path, _ shade: PaletteInkShade, lineWidth: CGFloat?,
                        drawing: PaletteBitmapDrawing, transform: CGAffineTransform) {
        let context = drawing.context
        context.saveGState()
        defer { context.restoreGState() }
        context.concatenate(transform)
        context.addPath(path.cgPath)
        if let width = lineWidth {
            context.setLineWidth(width)
            context.setLineCap(.butt)
            context.setLineJoin(.miter)
        }
        if case let .color(tone) = shade {
            let c = tone.components
            guard let color = CGColor(colorSpace: drawing.colorSpace, components: c) else {
                drawing.failed = true
                return
            }
            if lineWidth != nil {
                context.setStrokeColor(color)
                context.strokePath()
            } else {
                context.setFillColor(color)
                context.fillPath()
            }
            return
        }
        if lineWidth != nil { context.replacePathWithStrokedPath() }
        context.clip()
        let extend: CGGradientDrawingOptions = [.drawsBeforeStartLocation, .drawsAfterEndLocation]
        switch shade {
        case .color: break
        case let .linearGradient(value, start, end):
            if let gradient = drawing.gradient(value) {
                context.drawLinearGradient(gradient, start: start, end: end, options: extend)
            }
        case let .radialGradient(value, center, start, end):
            if let gradient = drawing.gradient(value) {
                context.drawRadialGradient(gradient, startCenter: center, startRadius: start,
                                           endCenter: center, endRadius: end, options: extend)
            }
        }
    }
}

/// Raster coverage is sampled at twice the output density, then downsampled
/// once. Output and temporary pixel backing each have an explicit aligned
/// row-byte bound; no large/unbounded target or retained high-resolution image.
struct PaletteRasterBufferPlan {
    static let maxOutputBytes = 384 * 1024
    static let factor = 2
    let width: Int
    let height: Int
    let outputStride: Int
    let sampleWidth: Int
    let sampleHeight: Int
    let sampleStride: Int

    var outputBytes: Int { outputStride * height }
    var sampleBytes: Int { sampleStride * sampleHeight }

    static func make(width: Int, height: Int) -> Self? {
        guard width > 0, height > 0, width <= 1536, height <= 384 else { return nil }
        func aligned(_ pixels: Int) -> Int { ((pixels * 4 + 63) / 64) * 64 }
        let sampleWidth = width * factor, sampleHeight = height * factor
        let plan = Self(width: width, height: height, outputStride: aligned(width),
                        sampleWidth: sampleWidth, sampleHeight: sampleHeight, sampleStride: aligned(sampleWidth))
        guard plan.outputBytes <= maxOutputBytes,
              plan.sampleBytes <= maxOutputBytes * factor * factor else { return nil }
        return plan
    }
}

/// At most one exact image for each of the five plain palettes. Each image
/// is capped at 384 KiB (including actual row padding), not an unbounded
/// resize history. Nothing is decoded for the four painting palettes or
/// on cold menu-only startup.
@MainActor
final class PaletteStaticBitmapCache {
    private struct Request: Equatable {
        let size: CGSize
        let scale: CGFloat
        let pixelWidth: Int
        let pixelHeight: Int
    }
    private struct Entry {
        let request: Request
        let image: CGImage
    }
    private var images: [String: Entry] = [:]
    static let maxImageBytes = PaletteRasterBufferPlan.maxOutputBytes

    var count: Int { images.count }
    var bytes: Int { images.values.reduce(0) { $0 + $1.image.bytesPerRow * $1.image.height } }

    func image(_ palette: WeavePalette, size: CGSize, scale: CGFloat) -> CGImage? {
        guard palette.art == nil, size.width.isFinite, size.height.isFinite, scale.isFinite,
              size.width >= 1, size.height >= 1, size.width <= 512, size.height <= 128,
              scale >= 1, scale <= 3 else { return nil }
        let w = Int(ceil(size.width * scale)), h = Int(ceil(size.height * scale))
        guard w > 0, h > 0, w * h * 4 <= Self.maxImageBytes else { return nil }
        let key = palette.rawValue
        let request = Request(size: size, scale: scale, pixelWidth: w, pixelHeight: h)
        if let old = images[key], old.request == request { return old.image }
        // Evict the prior variant before allocating the new one.
        images.removeValue(forKey: key)
        guard let image = PaletteArtwork.rasterImage(palette, size: size, width: w, height: h),
              image.width == w, image.height == h,
              image.bytesPerRow * image.height <= Self.maxImageBytes else { return nil }
        images[key] = Entry(request: request, image: image)
        return image
    }

    func release() { images.removeAll(keepingCapacity: false) }
}
