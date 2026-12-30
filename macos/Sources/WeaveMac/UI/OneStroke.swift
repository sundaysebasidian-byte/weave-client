import CoreGraphics
import Foundation

/// The home screen's one stroke (Android's WeaveStrandGeometry.kt): a thread across the page that,
/// once connected, ties a single loop at its middle.
struct OneStroke {
    static let count = 161
    /// The most of the line, around its middle, that the loop is tied in.
    static let loopWindow: CGFloat = 0.3

    private(set) var points: [CGPoint] = []
    private(set) var widths: [CGFloat] = []

    /// Where a half-written stroke ends.
    static func visiblePoints(reveal: CGFloat, writing: Bool) -> Int {
        guard writing else { return count }
        return min(count, max(2, Int((CGFloat(count) * min(1, 0.02 + reveal * 1.02)).rounded())))
    }

    /// `radius` is the loop's size (0 for a straight thread), `drift` the idle swell and `sag` how
    /// far the end of a failed attempt drops.
    init(x0: CGFloat, x1: CGFloat, base: CGFloat, radius: CGFloat, window: CGFloat, drift: CGFloat,
         driftPhase: CGFloat, sag: CGFloat, drawn: Int, maxWidth: CGFloat, minWidth: CGFloat) {
        let last = CGFloat(Self.count - 1)
        let lead = 0.5 - window / 2
        for i in 0..<drawn {
            let u = CGFloat(i) / last
            var x = x0 + (x1 - x0) * u
            var y = base + drift * sin(2 * .pi * 0.8 * u + driftPhase) * sin(.pi * u)
            if radius > 0 {
                let q = (u - lead) / window
                let phi = q > 0 && q < 1 ? 2 * .pi * q : 0
                x += radius * sin(phi)
                y -= radius * (1 - cos(phi)) * 0.7
            }
            if sag > 0 {
                let visible = CGFloat(i) / CGFloat(drawn - 1)
                let d = min(1, max(0, (visible - 0.84) / 0.16))
                y += sag * d * d
            }
            points.append(CGPoint(x: x, y: y))
            // A calligraphic taper: fine at both ends, full in the middle.
            widths.append(minWidth + (maxWidth - minWidth) * sqrt(max(0, sin(.pi * CGFloat(i) / CGFloat(drawn - 1)))))
        }
    }

    /// Where the loop crosses itself, as a fraction of the loop window for the first pass; the second
    /// pass is at 1 minus it. Nil when the loop is too small to cross.
    static func crossing(span: CGFloat, radius: CGFloat) -> CGFloat? {
        guard span > 0, radius * 2 * .pi > span * 1.0001 else { return nil }
        func f(_ q: CGFloat) -> CGFloat { 2 * span * q + 2 * radius * sin(2 * .pi * q) - span }
        var low: CGFloat = 0, high: CGFloat = 0.4999
        guard f(high) > 0 else { return nil }
        for _ in 0..<28 {
            let mid = (low + high) / 2
            if f(mid) < 0 { low = mid } else { high = mid }
        }
        return (low + high) / 2
    }
}
