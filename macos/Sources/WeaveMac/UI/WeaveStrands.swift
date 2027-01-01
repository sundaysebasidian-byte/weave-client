import SwiftUI

enum WeaveStage: Equatable { case idle, weaving, woven, frayed }

/// Eases the stroke from one stage to the next and keeps its own clock, so a change of speed never
/// jumps the motion.
@MainActor
final class StrandMotion {
    struct Values { var reveal, tension, fray, part, speed, glint: CGFloat
        var pull: CGFloat = 0 }

    private var from: Values?
    private var current = Values(reveal: 0, tension: 0, fray: 0, part: 0, speed: 0.35, glint: 0)
    private var key: (stage: WeaveStage, parted: Bool)?
    private var changed = Date.distantPast
    private var last: Date?
    private(set) var clock: CGFloat = 0
    private var woken = Date.distantPast
    private var length = 0.0
    private var knotReady: Bool?
    private var knotAt: Date?
    private var boost: CGFloat = 0
    let stroke = OneStroke()

    /// Invert the Android cubic Bezier by its x coordinate, not by time-as-y.
    static func eased(_ value: CGFloat, weave: Bool) -> CGFloat {
        let x = min(1, max(0, value))
        if x == 0 || x == 1 { return x }
        let x1: CGFloat = weave ? 0.45 : 0.4
        let x2: CGFloat = weave ? 0.3 : 0.2
        let y1: CGFloat = weave ? 0.05 : 0
        func curve(_ q: CGFloat, _ a: CGFloat, _ b: CGFloat) -> CGFloat {
            let u = 1 - q
            return 3 * u * u * q * a + 3 * u * q * q * b + q * q * q
        }
        var lo: CGFloat = 0, hi: CGFloat = 1
        for _ in 0..<20 {
            let mid = (lo + hi) / 2
            if curve(mid, x1, x2) < x { lo = mid } else { hi = mid }
        }
        return curve((lo + hi) / 2, y1, 1)
    }

    private static func knotPull(_ elapsed: Double) -> CGFloat {
        if elapsed < 0.19 { return eased(CGFloat(elapsed / 0.19), weave: false) }
        // Android's 190ms pull followed by the analytical damped spring.
        let t = max(0, elapsed - 0.19)
        let natural = sqrt(150.0), damping = 0.3
        let frequency = natural * sqrt(1 - damping * damping)
        return CGFloat(exp(-damping * natural * t) *
            (cos(frequency * t) + damping * natural / frequency * sin(frequency * t)))
    }

    /// Lets the stroke move for a while; it slows down before it stops.
    func wake(for seconds: Double, at date: Date = Date()) {
        woken = date
        length = seconds
    }

    private func pace(at date: Date) -> CGFloat {
        let elapsed = date.timeIntervalSince(woken)
        func ease(_ value: Double) -> CGFloat { let t = CGFloat(min(1, max(0, value))); return t * t * (3 - 2 * t) }
        return ease(elapsed / 0.8) * ease((length - elapsed) / 2.5)
    }

    static func target(_ stage: WeaveStage, parted: Bool) -> Values {
        switch stage {
        case .idle: Values(reveal: 0, tension: 0, fray: 0, part: 0, speed: 0.35, glint: 0)
        case .weaving: Values(reveal: 1, tension: 0.78, fray: 0, part: 0, speed: 1.7, glint: 0)
        case .woven: Values(reveal: 1, tension: 1, fray: 0, part: parted ? 1 : 0, speed: 1, glint: parted ? 0 : 1)
        case .frayed: Values(reveal: OneStroke.failedReveal, tension: 0.4, fray: 1, part: 0, speed: 0, glint: 0)
        }
    }

    func advance(to date: Date, stage: WeaveStage, parted: Bool, animated: Bool, traffic: Int = 0) -> Values {
        if key?.stage != stage || key?.parted != parted {
            from = key == nil ? nil : current
            key = (stage, parted)
            changed = date
        }
        let target = Self.target(stage, parted: parted)
        if let from, animated, date.timeIntervalSince(changed) < 1.7 {
            func mix(_ a: CGFloat, _ b: CGFloat, over seconds: Double, weave: Bool = true) -> CGFloat {
                let t = CGFloat(date.timeIntervalSince(changed) / seconds)
                return a + (b - a) * Self.eased(t, weave: weave)
            }
            current = Values(
                reveal: mix(from.reveal, target.reveal, over: stage == .idle ? 0.9 : 1.7, weave: stage != .idle),
                tension: mix(from.tension, target.tension, over: 1.4), fray: mix(from.fray, target.fray, over: 1.1),
                part: mix(from.part, target.part, over: 1.1), speed: mix(from.speed, target.speed, over: 1.6, weave: false),
                glint: mix(from.glint, target.glint, over: 0.9, weave: false))
        } else {
            current = target
            from = nil
        }
        let ready = stage == .woven && !parted && current.reveal > 0.98
        if !animated || !ready { knotAt = nil }
        else if knotReady == false { knotAt = date }
        knotReady = ready
        if let knotAt, animated {
            let elapsed = date.timeIntervalSince(knotAt)
            current.pull = elapsed < 2.5 ? Self.knotPull(elapsed) : 0
        } else { current.pull = 0 }

        let delta = CGFloat(min(0.1, max(0, last.map { date.timeIntervalSince($0) } ?? 0)))
        last = date
        let rate = animated && stage == .woven ? CGFloat(max(0, traffic)) : 0
        let targetBoost = min(1, max(0, log10(1 + rate / 1024) / 4))
        boost += (targetBoost - boost) * min(1, delta * 1.2)
        let pace: CGFloat = animated ? (stage == .weaving ? 1 : pace(at: date)) : 0
        clock = (clock + delta * (current.speed + boost * 1.4) * pace).truncatingRemainder(dividingBy: 100)
        var shown = current
        shown.glint *= pace
        return shown
    }
}

/// At rest the stroke lies across the page with a few loose hairlines beside it. Connecting ties one loop at its middle; a short glint then travels along it. A failed
/// attempt stops half written, and an exit that does not answer parts the line.
struct WeaveStrands: View, Equatable {
    nonisolated static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.stage == rhs.stage && lhs.parted == rhs.parted && lhs.active == rhs.active
    }

    let stage: WeaveStage
    var parted = false
    var active = true
    /// The home page: a warp behind the stroke, or the painting. Elsewhere it lies on plain paper.
    var home = true
    var traffic: @MainActor () -> Int = { 0 }
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.controlActiveState) private var controlState
    @Environment(\.pageShown) private var pageShown
    @State private var motion = StrandMotion()
    @State private var resting = false
    @State private var visits = 0

    private struct Wake: Equatable {
        var stage: WeaveStage
        var parted, active, focused, reduced: Bool
        var visits: Int
    }

    var body: some View {
        TimelineView(.animation(minimumInterval: frameInterval, paused: !active || !pageShown || reduceMotion || resting)) { timeline in
            Canvas { context, size in
                let values = motion.advance(to: timeline.date, stage: stage, parted: parted, animated: !reduceMotion, traffic: traffic())
                draw(context, size, values, clock: motion.clock, stroke: motion.stroke)
            }
        }
        .accessibilityHidden(true)
        .onHover { if $0 { visits += 1 } }
        // Every frame wakes the processor, so the stroke moves when something happens, when the window
        // comes forward or when the pointer visits it, and then lies still.
        .task(id: Wake(stage: stage, parted: parted, active: active && pageShown, focused: controlState != .inactive, reduced: reduceMotion, visits: visits)) {
            guard active, pageShown, !reduceMotion else { return }
            let seconds = stage == .frayed ? 1.9 : (controlState == .inactive || ProcessInfo.processInfo.isLowPowerModeEnabled ? 3.0 : 7)
            motion.wake(for: seconds)
            resting = false
            guard stage != .weaving, (try? await Task.sleep(for: .seconds(seconds))) != nil else { return }
            resting = true
        }
    }

    /// The stroke drifts slowly at rest, so it needs fewer frames.
    private var frameInterval: Double { stage == .idle ? 1.0 / 12 : 1.0 / 30 }

    /// Only the home page lets the stroke lie on the painting.
    private var art: MonetArt? { home ? WeavePalette.current.art : nil }
    private var line: Color { art == nil ? .weavePrimary : .weaveCanvasInk }

    /// Also exercised by the deterministic native-render replay (without changing system motion preferences).
    func draw(_ context: GraphicsContext, _ size: CGSize, _ values: StrandMotion.Values, clock t: CGFloat,
              stroke: OneStroke) {
        guard size.width > 0, size.height > 0 else { return }
        let h = size.height
        let layout = OneStroke.layout(width: size.width, height: h)
        let radius = layout.radius * values.tension * (1 + 0.025 * sin(2 * .pi * t / 10)) * (1 - 0.2 * values.pull)
        let writing = stage != .idle && values.reveal < 0.995
        let drawn = OneStroke.visiblePoints(reveal: values.reveal, writing: writing)
        let weight: CGFloat = art == nil ? 1 : 1.4
        stroke.shape(x0: layout.x0, x1: layout.x1, base: h / 2 + 0.62 * radius, radius: radius, window: layout.window,
                     drift: 5 * (1 - 0.8 * values.tension), driftPhase: -2 * .pi * 0.06 * t,
                     sag: values.fray * h * 0.22, drawn: drawn, maxWidth: 2.3 * weight, minWidth: 0.25 * weight, smooth: true)
        let ink = stage == .frayed ? (art == nil ? Color.weaveMuted.opacity(0.5) : .weaveCanvasInk.opacity(0.7)) : line

        if art == nil {
            if home { drawWarp(context, size) }
            // In a small mark the loose threads would only blur the stroke.
            if h >= 50 {
                drawCompanions(context, stroke, x0: layout.x0, x1: layout.x1, window: layout.window,
                               amount: writing ? values.reveal : 1, clock: t,
                               limit: values.part > 0.5 ? min(stroke.drawn, stroke.index(forCanonical: OneStroke.count / 2)) : stroke.drawn)
            }
        }

        // Avoid an offscreen layer altogether when there is no visible crossing.
        // The layer isolates only the ink when a transparent underpass is needed.
        let overpass: Int? = {
            guard values.tension > 0.5, values.fray == 0, values.part == 0,
                  let q = OneStroke.crossing(span: (layout.x1 - layout.x0) * layout.window, radius: radius) else { return nil }
            let j = OneStroke.overpassIndex(window: layout.window, crossing: q)
            return j >= 4 && j + 4 < drawn ? j : nil
        }()
        func paint(_ layer: GraphicsContext) {
            let last = stroke.drawn - 1
            if values.part == 0 || drawn < OneStroke.count {
                layer.fill(outline(stroke, 0, last), with: .color(ink))
            } else {
                let middle = (OneStroke.count - 1) / 2
                let space = Int((5 * values.part).rounded())
                layer.fill(outline(stroke, 0, stroke.index(forCanonical: middle - space)), with: .color(ink))
                if values.part < 1 { layer.fill(outline(stroke, stroke.index(forCanonical: middle + space), last), with: .color(ink.opacity(1 - values.part))) }
                var i = middle + space
                while i < drawn - 1 {
                    layer.fill(outline(stroke, stroke.index(forCanonical: i),
                                       stroke.index(forCanonical: min(i + 2, drawn - 1))), with: .color((art == nil ? Color.weaveError : line).opacity(values.part)))
                    i += 5
                }
            }
            let position = (t * 0.12).truncatingRemainder(dividingBy: 1.5) - 0.25
            let total = !writing && art == nil && values.part == 0 && values.glint > 0.01 &&
                position > -0.09 && position < 1.09 ? stroke.measure() : 0
            let centre = position * total
            let under = total > 0 && centre < stroke.lengths[stroke.index(forCanonical: (OneStroke.count - 1) / 2)]
            if under { drawGlint(layer, stroke, centre: centre, total: total, strength: values.glint) }
            if let j = overpass {
                var erase = layer
                erase.blendMode = .destinationOut
                erase.fill(outline(stroke, stroke.index(forCanonical: j - 2), stroke.index(forCanonical: j + 2), extra: 1.4), with: .color(.white))
                layer.fill(outline(stroke, stroke.index(forCanonical: j - 4), stroke.index(forCanonical: j + 4)), with: .color(ink))
            }
            if total > 0, !under { drawGlint(layer, stroke, centre: centre, total: total, strength: values.glint) }
        }
        if overpass != nil { context.drawLayer { layer in paint(layer) } }
        else { paint(context) }
    }

    private func drawWarp(_ context: GraphicsContext, _ size: CGSize) {
        var lines = Path()
        var x: CGFloat = 9
        while x < size.width {
            lines.addRect(CGRect(x: x, y: 0, width: 1, height: size.height))
            x += 18
        }
        let warp = Color.weaveInk.opacity(0.035)
        context.fill(lines, with: .linearGradient(
            Gradient(stops: [.init(color: .clear, location: 0), .init(color: warp, location: 0.3),
                             .init(color: warp, location: 0.7), .init(color: .clear, location: 1)]),
            startPoint: .zero, endPoint: CGPoint(x: 0, y: size.height)))
    }

    /// Hairlines beside the stroke gather into it before the loop.
    private func drawCompanions(_ context: GraphicsContext, _ stroke: OneStroke, x0: CGFloat, x1: CGFloat, window: CGFloat,
                                amount: CGFloat, clock: CGFloat, limit: Int) {
        for (side, alpha, phase) in [(-1.0, 0.46, 0.0), (1.0, 0.34, 1.7), (-1.9, 0.2, 3.1)] as [(CGFloat, Double, CGFloat)] {
            var path = Path()
            var open = false
            let shift = 2 * CGFloat.pi * 0.07 * clock + phase
            let phaseSine = sin(shift), phaseCosine = cos(shift)
            for i in 0..<limit {
                let u = stroke.positions[i]
                let edge = abs(u - 0.5) - window / 2
                guard edge >= 0 else { open = false; continue }
                let ease = min(1, edge / 0.25)
                let sway = stroke.companionWave(at: i, phaseSine: phaseSine, phaseCosine: phaseCosine)
                let spread = 11 * ease * ease * (3 - 2 * ease) * amount * (1 + 0.35 * sway)
                let point = CGPoint(x: stroke.points[i].x, y: stroke.points[i].y + side * spread)
                if open { path.addLine(to: point) } else { path.move(to: point) }
                open = true
            }
            let color = line.opacity(art == nil ? alpha : min(1, alpha * 1.5))
            context.stroke(path, with: .linearGradient(
                Gradient(stops: [.init(color: color.opacity(0), location: 0), .init(color: color, location: 0.18),
                                 .init(color: color, location: 0.82), .init(color: color.opacity(0), location: 1)]),
                startPoint: CGPoint(x: x0, y: 0), endPoint: CGPoint(x: x1, y: 0)),
                style: StrokeStyle(lineWidth: art == nil ? 0.6 : 0.85, lineCap: .round))
        }
    }

    /// Nested washes of the stroke's own shape build the light up without segments or seams.
    private func drawGlint(_ context: GraphicsContext, _ stroke: OneStroke, centre: CGFloat, total: CGFloat, strength: CGFloat) {
        let half = 0.09 * total
        guard half > 0 else { return }
        var below: CGFloat = 0
        for wash in 0..<12 {
            let reach = 1 - (CGFloat(wash) + 0.5) / 12
            let light = pow(cos(.pi / 2 * reach), 2)
            let from = max(centre - half * reach, 0), to = min(centre + half * reach, total)
            let alpha = 1 - (1 - light) / (1 - below)
            below = light
            guard to > from else { continue }
            var path = Path()
            var right: [CGPoint] = []
            func edge(_ i: Int, _ f: CGFloat) {
                let p = stroke.points[i], q = stroke.points[i + 1]
                let point = CGPoint(x: p.x + (q.x - p.x) * f, y: p.y + (q.y - p.y) * f)
                let along = stroke.lengths[i] + (stroke.lengths[i + 1] - stroke.lengths[i]) * f
                let a = stroke.points[max(0, f > 0 ? i : i - 1)], b = q
                let dx = -(b.y - a.y), dy = b.x - a.x
                let norm = max(0.0001, hypot(dx, dy))
                let fade = cos(.pi / 2 * min(1, abs(along - centre) / half))
                let width = stroke.widths[i] * (0.5 + 0.25 * fade) + 0.3 * fade
                let left = CGPoint(x: point.x + dx / norm * width, y: point.y + dy / norm * width)
                if right.isEmpty { path.move(to: left) } else { path.addLine(to: left) }
                right.append(CGPoint(x: point.x - dx / norm * width, y: point.y - dy / norm * width))
            }
            var i = 0
            while i < stroke.drawn - 2 && stroke.lengths[i + 1] <= from { i += 1 }
            edge(i, stroke.fraction(at: i, along: from))
            while i < stroke.drawn - 2 && stroke.lengths[i + 1] < to {
                i += 1
                edge(i, 0)
            }
            edge(i, stroke.fraction(at: i, along: to))
            for point in right.reversed() { path.addLine(to: point) }
            path.closeSubpath()
            context.fill(path, with: .color(Color.weaveGood.opacity(Double(strength * alpha))))
        }
    }

    /// The stroke as a filled outline, so its width can swell and taper along the line.
    private func outline(_ stroke: OneStroke, _ start: Int, _ end: Int, extra: CGFloat = 0) -> Path {
        var path = Path()
        var right: [CGPoint] = []
        let last = stroke.drawn - 1
        guard start < end, end <= last else { return Path() }
        right.reserveCapacity(end - start + 1)
        for i in start...end {
            let a = stroke.points[max(0, i - 1)], b = stroke.points[min(last, i + 1)]
            let dx = -(b.y - a.y), dy = b.x - a.x
            let length = hypot(dx, dy)
            guard length > 0.0001 else { continue }
            let half = stroke.widths[i] / 2 + extra
            let point = stroke.points[i]
            let left = CGPoint(x: point.x + dx / length * half, y: point.y + dy / length * half)
            if i == start { path.move(to: left) } else { path.addLine(to: left) }
            right.append(CGPoint(x: point.x - dx / length * half, y: point.y - dy / length * half))
        }
        for point in right.reversed() { path.addLine(to: point) }
        path.closeSubpath()
        return path
    }
}
