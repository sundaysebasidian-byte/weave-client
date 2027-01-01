import CoreGraphics
import Foundation

/// The Android home stroke, sampled in the same normalized 161 positions.
/// The middle is a prolate cycloid with two distinct passes through its crossing,
/// rather than a circle with a coincident tangent. One canvas owns these buffers.
final class OneStroke {
    static let count = 161
    static let failedReveal: CGFloat = 0.48
    static let maximumWindow: CGFloat = 0.3
    private static let tau: CGFloat = 2 * .pi

    private(set) var points = [CGPoint](repeating: .zero, count: OneStroke.count)
    private(set) var widths = [CGFloat](repeating: 0, count: OneStroke.count)
    private(set) var lengths = [CGFloat](repeating: 0, count: OneStroke.count)
    private(set) var drawn = OneStroke.count
    private let envelope = (0..<OneStroke.count).map { sin(.pi * CGFloat($0) / CGFloat(OneStroke.count - 1)) }
    private let waveSin = (0..<OneStroke.count).map { sin(OneStroke.tau * 0.8 * CGFloat($0) / CGFloat(OneStroke.count - 1)) }
    private let waveCos = (0..<OneStroke.count).map { cos(OneStroke.tau * 0.8 * CGFloat($0) / CGFloat(OneStroke.count - 1)) }
    private let companionSines = (0..<OneStroke.count).map { sin(OneStroke.tau * 1.3 * CGFloat($0) / CGFloat(OneStroke.count - 1)) }
    private let companionCosines = (0..<OneStroke.count).map { cos(OneStroke.tau * 1.3 * CGFloat($0) / CGFloat(OneStroke.count - 1)) }
    private var loopX = [CGFloat](repeating: 0, count: OneStroke.count)
    private var loopY = [CGFloat](repeating: 0, count: OneStroke.count)
    private var cachedWindow: CGFloat = -1
    private var tapered = 0
    private var previousMax: CGFloat = -1
    private var previousMin: CGFloat = -1

    static func visiblePoints(reveal: CGFloat, writing: Bool) -> Int {
        guard writing else { return count }
        return min(count, max(2, Int((CGFloat(count) * min(1, 0.02 + reveal * 1.02)).rounded())))
    }

    static func layout(width: CGFloat, height: CGFloat) -> (x0: CGFloat, x1: CGFloat, radius: CGFloat, window: CGFloat) {
        let x0 = width * 0.06, x1 = width * 0.94
        let radius = min(height * 0.24, 54)
        return (x0, x1, radius, min(maximumWindow, 2 * radius / max(1, x1 - x0)))
    }

    private func prepareLoop(_ window: CGFloat) {
        guard window > 0, window != cachedWindow else { return }
        cachedWindow = window
        let lead = 0.5 - window / 2
        for i in 0..<Self.count {
            let q = (CGFloat(i) / CGFloat(Self.count - 1) - lead) / window
            let phi = q > 0 && q < 1 ? Self.tau * q : 0
            loopX[i] = sin(phi)
            loopY[i] = 1 - cos(phi)
        }
    }

    func shape(x0: CGFloat, x1: CGFloat, base: CGFloat, radius: CGFloat, window: CGFloat,
               drift: CGFloat, driftPhase: CGFloat, sag: CGFloat = 0, drawn requested: Int = OneStroke.count,
               maxWidth: CGFloat, minWidth: CGFloat) {
        drawn = min(Self.count, max(2, requested))
        if radius > 0 { prepareLoop(window) }
        let phaseSine = sin(driftPhase), phaseCosine = cos(driftPhase)
        for i in 0..<drawn {
            let u = CGFloat(i) / CGFloat(Self.count - 1)
            var x = x0 + (x1 - x0) * u
            let wave = waveSin[i] * phaseCosine + waveCos[i] * phaseSine
            var y = base + drift * wave * envelope[i]
            if radius > 0 && window > 0 {
                x += radius * loopX[i]
                y -= radius * loopY[i] * 0.7
            }
            if sag > 0 {
                let visible = CGFloat(i) / CGFloat(drawn - 1)
                let d = min(1, max(0, (visible - 0.84) / 0.16))
                y += sag * d * d
            }
            points[i] = CGPoint(x: x, y: y)
        }
        if tapered != drawn || previousMax != maxWidth || previousMin != minWidth {
            tapered = drawn
            previousMax = maxWidth
            previousMin = minWidth
            for i in 0..<drawn {
                widths[i] = minWidth + (maxWidth - minWidth) *
                    sqrt(max(0, sin(.pi * CGFloat(i) / CGFloat(drawn - 1))))
            }
        }
    }

    func companionWave(at i: Int, phaseSine: CGFloat, phaseCosine: CGFloat) -> CGFloat {
        companionSines[i] * phaseCosine + companionCosines[i] * phaseSine
    }

    @discardableResult func measure() -> CGFloat {
        lengths[0] = 0
        for i in 1..<drawn {
            lengths[i] = lengths[i - 1] + hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        }
        return lengths[drawn - 1]
    }

    func fraction(at i: Int, along: CGFloat) -> CGFloat {
        let span = lengths[i + 1] - lengths[i]
        return span > 0 ? min(1, max(0, (along - lengths[i]) / span)) : 0
    }

    static func crossing(span: CGFloat, radius: CGFloat) -> CGFloat? {
        guard span > 0, radius * tau > span * 1.0001 else { return nil }
        func f(_ q: CGFloat) -> CGFloat { 2 * span * q + 2 * radius * sin(tau * q) - span }
        var lo: CGFloat = 0, hi: CGFloat = 0.4999
        guard f(hi) > 0 else { return nil }
        for _ in 0..<28 {
            let mid = (lo + hi) / 2
            if f(mid) < 0 { lo = mid } else { hi = mid }
        }
        return (lo + hi) / 2
    }

    static func overpassIndex(window: CGFloat, crossing q: CGFloat) -> Int {
        Int(((0.5 - window / 2 + window * (1 - q)) * CGFloat(count - 1)).rounded())
    }
}
