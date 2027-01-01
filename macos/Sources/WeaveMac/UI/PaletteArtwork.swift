import SwiftUI

/// The picture on a theme's card: the painting itself, or for the plain themes the same small line
/// drawing Android shows (PaletteArtwork.kt), on a 200 × 80 artboard.
struct PaletteArtwork: View {
    let palette: WeavePalette
    @Environment(\.colorScheme) private var scheme
    @State private var painting: CGImage?

    var body: some View {
        if let art = palette.art {
            GeometryReader { geometry in
                ZStack {
                    Color(hex: palette.colors(dark: scheme == .dark).paper)
                    if let painting = painting ?? art.currentPreviewImage() {
                        let height = geometry.size.width / MonetArt.canvas.width * MonetArt.canvas.height
                        let top = min(max(0, height * art.previewCentre - geometry.size.height / 2), max(0, height - geometry.size.height))
                        Image(decorative: painting, scale: 1)
                            .resizable()
                            .frame(width: geometry.size.width, height: max(height, geometry.size.height))
                            .offset(y: -top)
                            .frame(width: geometry.size.width, height: geometry.size.height, alignment: .top)
                            .overlay(Color.black.opacity(scheme == .dark ? 0.28 : 0))
                    }
                }
                .clipped()
            }
            .task(id: art) {
                if painting == nil, let image = await art.previewImage(), !Task.isCancelled {
                    painting = image
                }
            }
            .onDisappear { painting = nil }
        } else if palette == .system {
            // Both halves, as this one follows the Mac.
            ZStack {
                drawing(.light)
                drawing(.dark).mask(alignment: .trailing) {
                    GeometryReader { geometry in
                        Rectangle().frame(width: geometry.size.width / 2).offset(x: geometry.size.width / 2)
                    }
                }
            }
        } else {
            drawing(palette)
        }
    }

    private func drawing(_ palette: WeavePalette) -> some View {
        let paper = Color(hex: palette.colors(dark: palette == .dark).paper)
        return Canvas { context, size in
            context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(paper))
            var board = context
            let scale = min(size.width / 160, size.height / 80)
            board.translateBy(x: size.width / 2 - 100 * scale, y: size.height / 2 - 40 * scale)
            board.scaleBy(x: scale, y: scale)
            switch palette {
            case .whiteGreen: Self.fan(board)
            case .dark: Self.eclipse(board)
            case .paper: Self.ink(board)
            default: Self.silk(board)
            }
            let clear = paper.opacity(0)
            if size.width > 210 * scale {
                context.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
                    Gradient(stops: [.init(color: paper, location: 0), .init(color: clear, location: 0.18),
                                     .init(color: clear, location: 0.82), .init(color: paper, location: 1)]),
                    startPoint: CGPoint(x: size.width / 2 - 108 * scale, y: 0), endPoint: CGPoint(x: size.width / 2 + 108 * scale, y: 0)))
            }
            context.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
                Gradient(stops: [.init(color: clear, location: 0.66), .init(color: paper, location: 1)]),
                startPoint: .zero, endPoint: CGPoint(x: 0, y: size.height)))
        }
    }

    // Each family of curves is a single stroke, including the translucent crossings.
    private static func threads(_ context: GraphicsContext, _ count: Int, _ colors: [UInt32], from: CGPoint, to: CGPoint,
                                width: CGFloat = 0.75, _ trace: (inout Path, CGFloat) -> Void) {
        var path = Path()
        for index in 0...count { trace(&path, CGFloat(index) / CGFloat(count)) }
        context.stroke(path, with: .linearGradient(Gradient(colors: colors.map { Color(hex: $0) }), startPoint: from, endPoint: to),
                       lineWidth: width)
    }

    private static func wash(_ context: GraphicsContext, _ color: UInt32, _ opacity: Double, _ center: CGPoint, _ radius: CGFloat) {
        let tone = Color(hex: color)
        context.fill(Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)),
                     with: .radialGradient(Gradient(colors: [tone.opacity(opacity), tone.opacity(0)]), center: center,
                                           startRadius: 0, endRadius: radius))
    }

    private static func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x, y: y) }

    private static func silk(_ context: GraphicsContext) {
        let steel: UInt32 = 0x507391, frost: UInt32 = 0xBBCFDC, white: UInt32 = 0xFFFFFF
        wash(context, frost, 0.74, point(138, 6), 94)
        threads(context, 21, [frost, steel, white, steel, frost], from: point(0, 0), to: point(200, 0), width: 0.84) { path, t in
            path.move(to: point(-50, 64 - t * 56))
            path.addCurve(to: point(158 + 61 * t, -24), control1: point(52, -60 + 118 * t), control2: point(86 + 62 * t, 138 - 48 * t))
        }
        threads(context, 11, [steel, white, steel], from: point(4, 0), to: point(215, 0)) { path, t in
            path.move(to: point(-36, 58 + t * 42))
            path.addCurve(to: point(228, 79 - t * 70), control1: point(77, 52), control2: point(74 + t * 70, -55 + t * 28))
        }
    }

    private static func fan(_ context: GraphicsContext) {
        let green: UInt32 = 0x367955, lime: UInt32 = 0xB3CA7B
        wash(context, lime, 0.42, point(114, 12), 85)
        threads(context, 20, [green, lime, green], from: point(53, 12), to: point(178, 45), width: 0.87) { path, t in
            path.move(to: point(41, 62))
            path.addCurve(to: point(181, 3), control1: point(84, 65 - t * 62), control2: point(166, 71 - t * 53))
        }
        threads(context, 12, [lime, green], from: point(36, 0), to: point(104, 0)) { path, t in
            path.move(to: point(26, 11))
            path.addCurve(to: point(104, 53), control1: point(34, 40 - 36 * t), control2: point(69, 54 - 46 * t))
        }
        threads(context, 7, [lime, green, lime], from: point(14, 0), to: point(198, 0)) { path, t in
            path.move(to: point(-35, 47 + 28 * t))
            path.addCurve(to: point(235, 9 + 12 * t), control1: point(72, 91 - 6 * t), control2: point(183, 4 + 44 * t))
        }
    }

    private static func eclipse(_ context: GraphicsContext) {
        let orb = point(119, 37), pearl: UInt32 = 0xE2E8F2, night: UInt32 = 0x14161B
        wash(context, 0x717D94, 1, orb, 83)
        func disc(_ center: CGPoint, _ radius: CGFloat) -> Path {
            Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2))
        }
        func orbit(above: Bool) {
            var tilted = context
            tilted.translateBy(x: orb.x, y: orb.y)
            tilted.rotate(by: .degrees(-14))
            var path = Path()
            for index in 0...8 {
                let x = 49 + CGFloat(index) * 6.5, y = 6 + CGFloat(index) * 1.85
                var arc = Path()
                arc.addArc(center: .zero, radius: 1, startAngle: .degrees(above ? 180 : 0), endAngle: .degrees(above ? 360 : 180), clockwise: false)
                path.addPath(arc, transform: CGAffineTransform(scaleX: x, y: y))
            }
            let silver = [night, pearl, 0x7A879B, pearl, night].map { Color(hex: $0) }
            tilted.stroke(path, with: .linearGradient(Gradient(colors: silver), startPoint: point(-131, 0), endPoint: point(117, 0)), lineWidth: 0.75)
        }
        orbit(above: true)
        context.fill(disc(orb, 28.4), with: .linearGradient(Gradient(colors: [Color(hex: pearl), Color(hex: night)]),
                                                            startPoint: point(111, 17), endPoint: point(125, 58)))
        context.fill(disc(point(orb.x + 0.6, orb.y + 0.9), 27.4), with: .color(Color(hex: night)))
        orbit(above: false)
        context.fill(disc(point(46, 48), 2.1), with: .color(Color(hex: pearl)))
    }

    private static func ink(_ context: GraphicsContext) {
        let stone = Color(hex: 0x212122), ash = Color(hex: 0xB1B1AE)
        var tilted = context
        tilted.translateBy(x: 106, y: 34)
        tilted.rotate(by: .degrees(-24))
        tilted.translateBy(x: -106, y: -34)
        var path = Path()
        for index in 0...19 {
            let i = CGFloat(index)
            let x = 17 + i * 4.5, y = 10 + i * 2.7
            path.addEllipse(in: CGRect(x: 124 - 1.1 * i - x, y: 38 + 4 * sin(i * 0.29) - y, width: x * 2, height: y * 2))
        }
        tilted.stroke(path, with: .linearGradient(Gradient(colors: [ash, stone, ash, stone]), startPoint: point(33, 0), endPoint: point(174, 0)),
                      lineWidth: 0.7)
        tilted.fill(Path(ellipseIn: CGRect(x: 126 - 6.8, y: 37 - 6.8, width: 13.6, height: 13.6)), with: .color(stone))
    }
}
