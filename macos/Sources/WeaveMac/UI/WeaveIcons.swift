import SwiftUI

/// The Android client's line icons, drawn on its 24-point grid (WeaveApp.kt, ic_weave_mark.xml).
enum WeaveIcon {
    case mark, home, routes, subscriptions, transfer, diagnostics, settings
}

struct WeaveIconView: View {
    let icon: WeaveIcon
    var size: CGFloat = 22
    /// Tints the closed parts, as the chosen row of the rail shows.
    var filled = false

    var body: some View {
        WeaveIconShape(icon: icon)
            .stroke(style: StrokeStyle(lineWidth: (icon == .mark ? 2.1 : 1.8) * size / 24, lineCap: .round, lineJoin: .round))
            .background { if filled { WeaveIconShape(icon: icon, closedOnly: true).opacity(0.22) } }
            .frame(width: size, height: size)
            .accessibilityHidden(true)
    }
}

private struct WeaveIconShape: Shape {
    let icon: WeaveIcon
    var closedOnly = false

    func path(in rect: CGRect) -> Path {
        var path = Path()
        let scale = min(rect.width, rect.height) / 24
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: rect.minX + x * scale, y: rect.minY + y * scale) }
        func line(_ points: [(CGFloat, CGFloat)]) {
            path.move(to: p(points[0].0, points[0].1))
            for point in points.dropFirst() { path.addLine(to: p(point.0, point.1)) }
        }
        func circle(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) {
            path.addEllipse(in: CGRect(origin: p(x - r, y - r), size: CGSize(width: 2 * r * scale, height: 2 * r * scale)))
        }
        switch icon {
        case .mark:
            path.move(to: p(2, 15))
            path.addCurve(to: p(11, 6), control1: p(6, 15), control2: p(7, 6))
            path.addCurve(to: p(19, 18), control1: p(15, 6), control2: p(15, 18))
            path.addCurve(to: p(22, 16), control1: p(20.3, 18), control2: p(21.4, 17))
            path.move(to: p(2, 9))
            path.addCurve(to: p(10, 18), control1: p(5, 9), control2: p(6, 18))
            path.addCurve(to: p(19, 6), control1: p(14, 18), control2: p(15, 6))
            path.addCurve(to: p(22, 8), control1: p(20.3, 6), control2: p(21.4, 7))
        case .home:
            path.move(to: p(3.5, 10.5))
            path.addQuadCurve(to: p(4.4, 8.6), control: p(3.5, 9.3))
            path.addLine(to: p(10.6, 3.5))
            path.addQuadCurve(to: p(13.4, 3.5), control: p(12, 2.4))
            path.addLine(to: p(19.6, 8.6))
            path.addQuadCurve(to: p(20.5, 10.5), control: p(20.5, 9.3))
            path.addLine(to: p(20.5, 18))
            path.addQuadCurve(to: p(17.5, 21), control: p(20.5, 21))
            path.addLine(to: p(6.5, 21))
            path.addQuadCurve(to: p(3.5, 18), control: p(3.5, 21))
            path.closeSubpath()
            if closedOnly { break }
            line([(9, 17.2), (15, 17.2)])
        case .routes:
            circle(5.5, 5, 2.5)
            circle(18.3, 5.5, 2.5)
            circle(18.3, 18, 2.5)
            if closedOnly { break }
            path.move(to: p(5.5, 6.8))
            path.addLine(to: p(5.5, 14.5))
            path.addQuadCurve(to: p(9, 18), control: p(5.5, 18))
            path.addLine(to: p(15.8, 18))
            path.move(to: p(5.5, 11.8))
            path.addCurve(to: p(15.8, 5.5), control1: p(12, 11.8), control2: p(11.3, 5.5))
        case .diagnostics:
            if closedOnly { break }
            line([(2.5, 12.5), (7, 12.5), (9.5, 5), (14, 19), (16.5, 12.5), (21.5, 12.5)])
        case .subscriptions:
            line([(12, 2.8), (22, 8), (12, 13.2), (2, 8), (12, 2.8)])
            if closedOnly { break }
            line([(2, 12.3), (12, 17.5), (22, 12.3)])
            line([(2, 16.6), (12, 21.8), (22, 16.6)])
        case .transfer:
            if closedOnly { break }
            line([(4, 8), (20, 8), (15.5, 3.5)])
            line([(20, 16), (4, 16), (8.5, 20.5)])
        case .settings:
            circle(8.6, 7, 2.5)
            circle(15.4, 17, 2.5)
            if closedOnly { break }
            line([(2.5, 7), (6.1, 7)])
            line([(11.1, 7), (21.5, 7)])
            line([(2.5, 17), (12.9, 17)])
            line([(17.9, 17), (21.5, 17)])
        }
        return path
    }
}
