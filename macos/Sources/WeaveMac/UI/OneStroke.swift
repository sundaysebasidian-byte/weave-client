import CoreGraphics
import Foundation

/// Equal parameter steps on each side of the join. The incoming and outgoing
/// threads touch the very same point of the circle, with the same velocity.
struct OneStroke {
    static let join = 48
    static let turn = 96
    static let count = 2 * join + turn + 1

    private(set) var points: [CGPoint] = []
    private(set) var widths: [CGFloat] = []

    static func visiblePoints(reveal: CGFloat, writing: Bool) -> Int {
        guard writing else { return count }
        return min(count, max(2, Int((CGFloat(count) * min(1, 0.02 + reveal * 1.02)).rounded())))
    }

    // Cache the unit circle, including the shared endpoint, between frames.
    private static let circle: [CGPoint] = (0...turn).map { step in
        guard step != 0, step != turn else { return .zero }
        let angle = CGFloat(step) * 2 * .pi / CGFloat(turn)
        return CGPoint(x: sin(angle), y: cos(angle) - 1)
    }

    init(x0: CGFloat, x1: CGFloat, base: CGFloat, radius: CGFloat, drift: CGFloat,
         driftPhase: CGFloat, sag: CGFloat, drawn: Int, maxWidth: CGFloat, minWidth: CGFloat) {
        let middle = (x0 + x1) / 2
        let half = (x1 - x0) / 2
        let r = min(max(0, radius), max(0, half / 2))
        // Hermite ease-out to the circle's speed in points per sample.
        let tangent = 2 * CGFloat.pi * r * CGFloat(Self.join) / CGFloat(Self.turn)
        let right = Self.join + Self.turn
        points.reserveCapacity(drawn)
        widths.reserveCapacity(drawn)
        for i in 0..<drawn {
            var point: CGPoint
            var width = maxWidth
            if (Self.join...right).contains(i) {
                let unit = Self.circle[i - Self.join]
                point = CGPoint(x: middle + r * unit.x, y: base + r * unit.y)
            } else {
                let before = i < Self.join
                let q = CGFloat(before ? Self.join - i : i - right) / CGFloat(Self.join)
                let distance = q * (tangent + (half - tangent) * q * (2 - q))
                let u = before ? (1 - q) / 2 : (1 + q) / 2
                let sway = drift * sin(1.6 * .pi * u + driftPhase) * sin(.pi * u) * q * q
                point = CGPoint(x: middle + (before ? -distance : distance), y: base + sway)
                width -= (maxWidth - minWidth) * q * q
            }
            if sag > 0 {
                let d = min(1, max(0, (CGFloat(i) / CGFloat(drawn - 1) - 0.84) / 0.16))
                point.y += sag * d * d
            }
            points.append(point)
            widths.append(width)
        }
    }
}
