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
    private(set) var canonicalDrawn = OneStroke.count
    private(set) var positions = (0..<OneStroke.count).map { CGFloat($0) / CGFloat(OneStroke.count - 1) }
    private var canonicalIndices = Array(0..<OneStroke.count)
    private var envelope: [CGFloat] = []
    private var waveSin: [CGFloat] = []
    private var waveCos: [CGFloat] = []
    private var companionSines: [CGFloat] = []
    private var companionCosines: [CGFloat] = []
    private var loopX: [CGFloat] = []
    private var loopY: [CGFloat] = []
    private var gridWindow: CGFloat = -1
    private var gridSmooth = false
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

    /// Preserve all 161 Android parameters, adding subdivisions only around
    /// the knot on wider displays. The original Android maximum window has
    /// 48 intervals; target the same local density without densifying the tails.
    private func prepareGrid(window: CGFloat, smooth: Bool) {
        guard window != gridWindow || smooth != gridSmooth else { return }
        gridWindow = window
        gridSmooth = smooth
        positions.removeAll(keepingCapacity: true)
        canonicalIndices.removeAll(keepingCapacity: true)
        let intervals = Self.count - 1
        let lead = 0.5 - window / 2, end = 0.5 + window / 2
        let inside = max(CGFloat(1), window * CGFloat(intervals))
        let subdivisions = smooth && window > 0 ? Int(ceil(48 / inside)) : 1
        for i in 0..<intervals {
            let left = CGFloat(i) / CGFloat(intervals), right = CGFloat(i + 1) / CGFloat(intervals)
            canonicalIndices.append(positions.count)
            positions.append(left)
            if smooth && subdivisions > 1 && left < end && right > lead {
                for d in 1..<subdivisions {
                    positions.append(left + (right - left) * CGFloat(d) / CGFloat(subdivisions))
                }
            }
        }
        canonicalIndices.append(positions.count)
        positions.append(1)
        envelope = positions.map { sin(.pi * $0) }
        waveSin = positions.map { sin(Self.tau * 0.8 * $0) }
        waveCos = positions.map { cos(Self.tau * 0.8 * $0) }
        companionSines = positions.map { sin(Self.tau * 1.3 * $0) }
        companionCosines = positions.map { cos(Self.tau * 1.3 * $0) }
        points = [CGPoint](repeating: .zero, count: positions.count)
        widths = [CGFloat](repeating: 0, count: positions.count)
        lengths = [CGFloat](repeating: 0, count: positions.count)
        loopX = [CGFloat](repeating: 0, count: positions.count)
        loopY = [CGFloat](repeating: 0, count: positions.count)
        cachedWindow = -1
        tapered = 0
    }

    func index(forCanonical i: Int) -> Int {
        canonicalIndices[min(Self.count - 1, max(0, i))]
    }

    private func prepareLoop(_ window: CGFloat) {
        guard window > 0, window != cachedWindow else { return }
        cachedWindow = window
        let lead = 0.5 - window / 2
        for i in positions.indices {
            let q = (positions[i] - lead) / window
            let phi = q > 0 && q < 1 ? Self.tau * q : 0
            loopX[i] = sin(phi)
            loopY[i] = 1 - cos(phi)
        }
    }

    func shape(x0: CGFloat, x1: CGFloat, base: CGFloat, radius: CGFloat, window: CGFloat,
               drift: CGFloat, driftPhase: CGFloat, sag: CGFloat = 0, drawn requested: Int = OneStroke.count,
               maxWidth: CGFloat, minWidth: CGFloat, smooth: Bool = false) {
        prepareGrid(window: window, smooth: smooth)
        canonicalDrawn = min(Self.count, max(2, requested))
        drawn = index(forCanonical: canonicalDrawn - 1) + 1
        let lastVisible = positions[drawn - 1]
        if radius > 0 { prepareLoop(window) }
        let phaseSine = sin(driftPhase), phaseCosine = cos(driftPhase)
        for i in 0..<drawn {
            let u = positions[i]
            var x = x0 + (x1 - x0) * u
            let wave = waveSin[i] * phaseCosine + waveCos[i] * phaseSine
            var y = base + drift * wave * envelope[i]
            if radius > 0 && window > 0 {
                x += radius * loopX[i]
                y -= radius * loopY[i] * 0.7
            }
            if sag > 0 {
                let visible = u / lastVisible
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
                    sqrt(max(0, sin(.pi * positions[i] / lastVisible)))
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
