import SwiftUI

enum WeaveStage: Equatable { case idle, weaving, woven, frayed }

/// Eases the stroke from one stage to the next and keeps its own clock, so a change of speed never
/// jumps the motion.
@MainActor
private final class StrandMotion {
    struct Values { var reveal, tension, fray, part, speed, glint: CGFloat }

    private var from: Values?
    private var current = Values(reveal: 0, tension: 0, fray: 0, part: 0, speed: 0.35, glint: 0)
    private var key: (stage: WeaveStage, parted: Bool)?
    private var changed = Date.distantPast
    private var last: Date?
    private(set) var clock: CGFloat = 0
    private var woken = Date.distantPast
    private var length = 0.0

    /// Lets the stroke move for a while; it slows down before it stops.
    func wake(for seconds: Double) {
        woken = Date()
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
        case .frayed: Values(reveal: 0.48, tension: 0.4, fray: 1, part: 0, speed: 0, glint: 0)
        }
    }

    func advance(to date: Date, stage: WeaveStage, parted: Bool, animated: Bool) -> Values {
        if key?.stage != stage || key?.parted != parted {
            from = key == nil ? nil : current
            key = (stage, parted)
            changed = date
        }
        let target = Self.target(stage, parted: parted)
        if let from, animated {
            func mix(_ a: CGFloat, _ b: CGFloat, over seconds: Double) -> CGFloat {
                let t = CGFloat(min(1, max(0, date.timeIntervalSince(changed) / seconds)))
                return a + (b - a) * t * t * (3 - 2 * t)
            }
            current = Values(
                reveal: mix(from.reveal, target.reveal, over: stage == .idle ? 0.9 : 1.7),
                tension: mix(from.tension, target.tension, over: 1.4), fray: mix(from.fray, target.fray, over: 1.1),
                part: mix(from.part, target.part, over: 1.1), speed: mix(from.speed, target.speed, over: 1.6),
                glint: mix(from.glint, target.glint, over: 2.4))
        } else {
            current = target
        }
        let delta = CGFloat(min(0.1, max(0, last.map { date.timeIntervalSince($0) } ?? 0)))
        last = date
        // 100 seconds holds whole cycles of every motion here.
        let pace = stage == .weaving ? 1 : pace(at: date)
        clock = (clock + delta * current.speed * pace).truncatingRemainder(dividingBy: 100)
        var shown = current
        shown.glint *= pace
        return shown
    }
}

/// At rest the stroke lies across the page with a few loose hairlines beside it. Connecting writes it
/// from left to right and ties one loop at its middle; a short glint then travels along it. A failed
/// attempt stops half written, and an exit that does not answer parts the line.
struct WeaveStrands: View {
    let stage: WeaveStage
    var parted = false
    var active = true
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.controlActiveState) private var controlState
    @State private var motion = StrandMotion()
    @State private var resting = false
    @State private var visits = 0

    private struct Wake: Equatable {
        var stage: WeaveStage
        var parted, active, focused: Bool
        var visits: Int
    }

    var body: some View {
        TimelineView(.animation(minimumInterval: frameInterval, paused: !active || reduceMotion || resting)) { timeline in
            Canvas { context, size in
                let values = motion.advance(to: timeline.date, stage: stage, parted: parted, animated: !reduceMotion)
                draw(context, size, values, clock: motion.clock)
            }
        }
        .accessibilityHidden(true)
        .onHover { if $0 { visits += 1 } }
        // Every frame wakes the processor, so the stroke moves when something happens, when the window
        // comes forward or when the pointer visits it, and then lies still.
        .task(id: Wake(stage: stage, parted: parted, active: active, focused: controlState != .inactive, visits: visits)) {
            guard active else { return }
            let seconds = controlState == .inactive ? 4.0 : 14
            motion.wake(for: seconds)
            resting = false
            guard stage != .weaving, (try? await Task.sleep(for: .seconds(seconds))) != nil else { return }
            resting = true
        }
    }

    /// The stroke drifts slowly at rest, so it needs fewer frames.
    private var frameInterval: Double { stage == .idle ? 1.0 / 12 : 1.0 / 30 }

    private var art: MonetArt? { WeavePalette.current.art }
    private var line: Color { art == nil ? .weavePrimary : .weaveCanvasInk }

    private func draw(_ context: GraphicsContext, _ size: CGSize, _ values: StrandMotion.Values, clock t: CGFloat) {
        let w = size.width, h = size.height
        let x0 = w * 0.06, x1 = w * 0.94
        let maxRadius = min(h * 0.24, 54)
        let window = min(OneStroke.loopWindow, 2 * maxRadius / max(1, x1 - x0))
        let radius = maxRadius * values.tension * (1 + 0.025 * sin(2 * .pi * t / 10))
        let writing = stage != .idle && values.reveal < 0.995
        let drawn = OneStroke.visiblePoints(reveal: values.reveal, writing: writing)
        let stroke = OneStroke(x0: x0, x1: x1, base: h / 2 + 0.62 * radius, radius: radius, window: window,
                               drift: 5 * (1 - 0.8 * values.tension), driftPhase: -2 * .pi * 0.06 * t,
                               sag: values.fray * h * 0.22, drawn: drawn, maxWidth: art == nil ? 2.3 : 3.2, minWidth: art == nil ? 0.25 : 0.5)
        let ink = stage == .frayed ? (art == nil ? Color.weaveMuted.opacity(0.5) : .weaveCanvasInk.opacity(0.7)) : line

        if art == nil { drawWarp(context, size) }
        drawCompanions(context, stroke, x0: x0, x1: x1, window: window, amount: writing ? values.reveal : 1,
                       clock: t, limit: values.part > 0.5 ? min(drawn, OneStroke.count / 2) : drawn)

        let last = drawn - 1
        if values.part == 0 || drawn < OneStroke.count {
            context.fill(outline(stroke, 0, last), with: .color(ink))
        } else {
            let middle = (OneStroke.count - 1) / 2
            let space = Int((5 * values.part).rounded())
            context.fill(outline(stroke, 0, middle - space), with: .color(ink))
            if values.part < 1 { context.fill(outline(stroke, middle + space, last), with: .color(ink.opacity(1 - values.part))) }
            var i = middle + space
            while i < last {
                context.fill(outline(stroke, i, min(i + 2, last)), with: .color((art == nil ? Color.weaveError : line).opacity(values.part)))
                i += 5
            }
        }

        // The glint passes under the crossing on the way in and over it afterwards.
        let position = (t * 0.12).truncatingRemainder(dividingBy: 1.5) - 0.25
        let glint = !writing && position > -0.09 && position < 1.09 ? values.glint : 0
        let centre = position * CGFloat(OneStroke.count - 1)
        let under = centre < CGFloat(OneStroke.count - 1) / 2
        if glint > 0.01, under { drawGlint(context, stroke, centre: centre, strength: glint) }
        // Where the loop crosses itself the second pass goes over the first.
        if values.tension > 0.5, values.fray == 0, values.part == 0,
           let crossing = OneStroke.crossing(span: (x1 - x0) * window, radius: radius) {
            let j = Int((((0.5 - window / 2) + window * (1 - crossing)) * CGFloat(OneStroke.count - 1)).rounded())
            if j + 4 < drawn {
                // Cut out rather than painted over, so any background shows through the gap.
                var cut = context
                cut.blendMode = .destinationOut
                cut.fill(outline(stroke, j - 2, j + 2, extra: 1.4), with: .color(.black))
                context.fill(outline(stroke, j - 4, j + 4), with: .color(ink))
            }
        }
        if glint > 0.01, !under { drawGlint(context, stroke, centre: centre, strength: glint) }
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
    private func drawCompanions(_ context: GraphicsContext, _ stroke: OneStroke, x0: CGFloat, x1: CGFloat,
                                window: CGFloat, amount: CGFloat, clock: CGFloat, limit: Int) {
        for (side, alpha, phase) in [(-1.0, 0.46, 0.0), (1.0, 0.34, 1.7), (-1.9, 0.2, 3.1)] as [(CGFloat, Double, CGFloat)] {
            var path = Path()
            var open = false
            for i in 0..<limit {
                let u = CGFloat(i) / CGFloat(OneStroke.count - 1)
                let edge = abs(u - 0.5) - window / 2
                guard edge >= 0 else { open = false; continue }
                let ease = min(1, edge / 0.25)
                let turn: CGFloat = 2 * .pi
                let sway = sin(turn * (1.3 * u + 0.07 * clock) + phase)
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
    private func drawGlint(_ context: GraphicsContext, _ stroke: OneStroke, centre: CGFloat, strength: CGFloat) {
        let half = 0.09 * CGFloat(OneStroke.count - 1)
        for wash in 0..<6 {
            let reach = half * (1 - (CGFloat(wash) + 0.5) / 6)
            let from = max(0, Int((centre - reach).rounded()))
            let to = min(stroke.points.count - 1, Int((centre + reach).rounded()))
            guard to > from else { continue }
            context.fill(outline(stroke, from, to, extra: 0.15 + 0.08 * CGFloat(wash)),
                         with: .color((art.map { Color(hex: $0.glint) } ?? .weaveGood).opacity(0.3 * strength)))
        }
    }

    /// The stroke as a filled outline, so its width can swell and taper along the line.
    private func outline(_ stroke: OneStroke, _ start: Int, _ end: Int, extra: CGFloat = 0) -> Path {
        var left: [CGPoint] = [], right: [CGPoint] = []
        let last = stroke.points.count - 1
        guard start < end, end <= last else { return Path() }
        for i in start...end {
            let a = stroke.points[max(0, i - 1)], b = stroke.points[min(last, i + 1)]
            let dx = -(b.y - a.y), dy = b.x - a.x
            let length = max(0.0001, hypot(dx, dy))
            let half = stroke.widths[i] / 2 + extra
            let point = stroke.points[i]
            left.append(CGPoint(x: point.x + dx / length * half, y: point.y + dy / length * half))
            right.append(CGPoint(x: point.x - dx / length * half, y: point.y - dy / length * half))
        }
        var path = Path()
        path.addLines(left + right.reversed())
        path.closeSubpath()
        return path
    }
}
