import AppKit
import CryptoKit
import ImageIO
import SwiftUI
import Testing
import WeaveCoreRuntime
import WeaveCoreBroker
import WeaveImport
@testable import WeaveMac

@Suite("Home screen", .serialized) @MainActor
struct HomeScreenTests {
    @Test func plainPaletteBitmapCacheIsBoundedExactAndReleasable() throws {
        let cache = PaletteStaticBitmapCache()
        let size = CGSize(width: 208, height: 64)
        let plan = try #require(PaletteRasterBufferPlan.make(width: 416, height: 128))
        #expect(plan.sampleWidth == 832 && plan.sampleHeight == 256)
        #expect(plan.outputBytes <= PaletteRasterBufferPlan.maxOutputBytes)
        #expect(plan.sampleBytes <= 4 * PaletteRasterBufferPlan.maxOutputBytes)
        #expect(PaletteRasterBufferPlan.make(width: 1536, height: 384) == nil)
        #expect(PaletteRasterBufferPlan.make(width: Int.max, height: 128) == nil)

        let first = try #require(cache.image(.light, size: size, scale: 2))
        let repeatImage = try #require(cache.image(.light, size: size, scale: 2))
        #expect(first === repeatImage)
        #expect(first.width == 416 && first.height == 128)
        let resized = try #require(cache.image(.light, size: CGSize(width: 224, height: 64), scale: 2))
        #expect(resized !== first && resized.width == 448)
        #expect(cache.count == 1)
        let low = try #require(cache.image(.light, size: size, scale: 1))
        #expect(low.width == 208 && low.height == 64 && low !== resized)
        for palette in [WeavePalette.system, .whiteGreen, .dark, .paper] {
            _ = try #require(cache.image(palette, size: size, scale: 2))
        }
        #expect(cache.count == 5)
        #expect(cache.bytes > 0 && cache.bytes <= 5 * PaletteStaticBitmapCache.maxImageBytes)
        let before = cache.bytes
        #expect(cache.image(.sunrise, size: size, scale: 2) == nil)
        #expect(cache.image(.light, size: CGSize(width: 512, height: 128), scale: 3) == nil)
        #expect(cache.image(.light, size: CGSize(width: CGFloat.infinity, height: 64), scale: 2) == nil)
        #expect(cache.image(.light, size: size, scale: 0) == nil)
        #expect(cache.count == 5 && cache.bytes == before)
        cache.release()
        #expect(cache.count == 0 && cache.bytes == 0)
    }

    // Both backends render the same original artboard geometry at actual
    // palette-card dimensions. Native anti-aliasing may differ at hairlines;
    // guard gross color changes, orientation, clipping and opaque paper. The
    // real product view is also captured, not just the direct CPU image.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func staticPaletteBitmapsMatchNativeVectorArtwork() throws {
        let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { PaletteArtwork.releaseStaticPreviews() }
        let cache = PaletteStaticBitmapCache()
        func rgba(_ image: CGImage) throws -> [UInt8] {
            let width = image.width, height = image.height
            let space = try #require(CGColorSpace(name: CGColorSpace.sRGB))
            var result = [UInt8](repeating: 0, count: width * height * 4)
            let ok = result.withUnsafeMutableBytes { data in
                guard let c = CGContext(data: data.baseAddress, width: width, height: height, bitsPerComponent: 8,
                                        bytesPerRow: width * 4, space: space,
                                        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue |
                                            CGBitmapInfo.byteOrder32Big.rawValue) else { return false }
                c.interpolationQuality = .none
                c.draw(image, in: CGRect(x: 0, y: 0, width: CGFloat(width), height: CGFloat(height)))
                return true
            }
            try #require(ok)
            return result
        }
        func compare(_ a: CGImage, _ b: CGImage, label: String) throws {
            try #require(a.width == b.width && a.height == b.height)
            let x = try rgba(a), y = try rgba(b)
            var sum = 0, histogram = [Int](repeating: 0, count: 256), alphaFailures = 0
            let pixels = a.width * a.height
            for i in stride(from: 0, to: x.count, by: 4) {
                if x[i + 3] != 255 || y[i + 3] != 255 { alphaFailures += 1 }
                let d0 = abs(Int(x[i]) - Int(y[i])), d1 = abs(Int(x[i + 1]) - Int(y[i + 1])), d2 = abs(Int(x[i + 2]) - Int(y[i + 2]))
                sum += d0 + d1 + d2
                histogram[max(d0, max(d1, d2))] += 1
            }
            var running = 0, p95 = 255
            for i in 0..<256 {
                running += histogram[i]
                if running * 100 >= pixels * 95 { p95 = i; break }
            }
            let mean = Double(sum) / Double(pixels * 3)
            let strong = Double(histogram[33...].reduce(0, +)) / Double(pixels)
            print("PaletteRaster \(label) pixels=\(pixels) meanRGB=\(mean) p95MaxChannel=\(p95) strongFraction=\(strong) alphaFailures=\(alphaFailures)")
            #expect(alphaFailures == 0)
            #expect(mean <= 3.0)
            #expect(p95 <= 14)
            #expect(strong <= 0.03)
        }
        for palette in [WeavePalette.system, .light, .whiteGreen, .dark, .paper] {
            for width in [128, 208] {
                for scale in [1, 2] {
                    let size = CGSize(width: CGFloat(width), height: 64)
                    let vector = ImageRenderer(content: PaletteArtwork.vectorArtwork(palette)
                        .frame(width: size.width, height: size.height))
                    vector.scale = CGFloat(scale)
                    let reference = try #require(vector.cgImage)
                    let raster = try #require(cache.image(palette, size: size, scale: CGFloat(scale)))
                    try compare(reference, raster, label: "\(palette.rawValue)-\(width)-\(scale)x-direct")
                    if width == 208 && scale == 2 {
                        PaletteArtwork.releaseStaticPreviews()
                        let display = ImageRenderer(content: PaletteArtwork(palette: palette)
                            .frame(width: size.width, height: size.height)
                            .environment(\.displayScale, CGFloat(scale)))
                        display.scale = CGFloat(scale)
                        let displayed = try #require(display.cgImage)
                        #expect(PaletteArtwork.cachedStaticPreviewCount == 1)
                        try compare(reference, displayed, label: "\(palette.rawValue)-live")
                        for (name, image) in [("vector", reference), ("bitmap", displayed)] {
                            let png = try #require(NSBitmapImageRep(cgImage: image).representation(using: .png, properties: [:]))
                            try png.write(to: directory.appendingPathComponent("palette-static-\(palette.rawValue)-\(name).png"))
                        }
                    }
                }
            }
        }
    }

    @Test func monogramReadsFlagsAndWholeWords() {
        #expect(ExitMonogram.of("🇯🇵 东京 01") == "JP")
        #expect(ExitMonogram.of("香港 IEPL") == "HK")
        #expect(ExitMonogram.of("US-usa-02") == "US")
        #expect(ExitMonogram.of("印度尼西亚 1") == "ID")
        #expect(ExitMonogram.of("Jerusalem") == nil)
    }

    @Test func strokeMatchesAndroidCycloidAtEverySample() {
        let stroke = OneStroke()
        for w: CGFloat in [320, 620, 1080, 1440, 2800] {
            for h: CGFloat in [150, 180, 300] {
                let layout = OneStroke.layout(width: w, height: h)
                let span = layout.x1 - layout.x0
                for tension: CGFloat in [0, 0.4, 0.78, 1] {
                    let radius = layout.radius * tension
                    let base = h / 2 + 0.62 * radius
                    let drift = 5 * (1 - 0.8 * tension)
                    for drawn in [2, 78, OneStroke.count] {
                        stroke.shape(x0: layout.x0, x1: layout.x1, base: base, radius: radius, window: layout.window,
                                     drift: drift, driftPhase: 0.7, sag: 0, drawn: drawn, maxWidth: 2.3, minWidth: 0.25)
                        #expect(stroke.drawn == drawn)
                        // Independent direct formula from Android 0.8.42, not the cached implementation.
                        for i in 0..<drawn {
                            let u = CGFloat(i) / CGFloat(OneStroke.count - 1)
                            let q = (u - (0.5 - layout.window / 2)) / layout.window
                            let angle = q > 0 && q < 1 ? 2 * CGFloat.pi * q : 0
                            let x = layout.x0 + span * u + radius * sin(angle)
                            let y = base + drift * sin(2 * .pi * 0.8 * u + 0.7) * sin(.pi * u) -
                                0.7 * radius * (1 - cos(angle))
                            let envelope: CGFloat = sin(CGFloat.pi * CGFloat(i) / CGFloat(drawn - 1))
                            let weight: CGFloat = 0.25 + (2.3 - 0.25) * sqrt(max(CGFloat.zero, envelope))
                            #expect(abs(stroke.points[i].x - x) < 0.000001)
                            #expect(abs(stroke.points[i].y - y) < 0.000001)
                            #expect(abs(stroke.widths[i] - weight) < 0.000001)
                            if tension == 0, i > 0 { #expect(stroke.points[i].x > stroke.points[i - 1].x) }
                        }
                        #expect(stroke.measure() > 0)
                    }
                }
                let loopSpan = span * layout.window
                let q = OneStroke.crossing(span: loopSpan, radius: layout.radius)
                #expect(q != nil)
                if let q {
                    #expect(q > 0 && q < 0.49)
                    let x: (CGFloat) -> CGFloat = { loopSpan * $0 + layout.radius * sin(2 * .pi * $0) }
                    let y: (CGFloat) -> CGFloat = { -0.7 * layout.radius * (1 - cos(2 * .pi * $0)) }
                    #expect(abs(x(q) - x(1 - q)) < 0.00001)
                    #expect(abs(y(q) - y(1 - q)) < 0.00001)
                    let angle = 2 * CGFloat.pi * q
                    let dx = loopSpan + 2 * .pi * layout.radius * cos(angle)
                    let dy = -0.7 * layout.radius * 2 * .pi * sin(angle)
                    // The two tangents have opposite nonzero slopes (old tangent circle fails).
                    #expect(abs(2 * dx * dy) > 1)
                    #expect(OneStroke.overpassIndex(window: layout.window, crossing: q) > 80)
                }
                #expect(OneStroke.crossing(span: loopSpan, radius: 0) == nil)
            }
        }
        #expect(OneStroke.visiblePoints(reveal: 0, writing: true) == 3)
        #expect(OneStroke.visiblePoints(reveal: 0.3, writing: false) == OneStroke.count)
        #expect(OneStroke.visiblePoints(reveal: OneStroke.failedReveal, writing: true) == 82)
    }

    @Test func denseKnotKeepsEveryCanonicalPointAndDoesNotDensifyTails() {
        for width: CGFloat in [320, 620, 1080, 1440, 2800] {
            for height: CGFloat in [150, 180, 300] {
                let layout = OneStroke.layout(width: width, height: height)
                let original = OneStroke(), dense = OneStroke()
                for drawn in [3, 82, OneStroke.count] {
                    for (stroke, smooth) in [(original, false), (dense, true)] {
                        stroke.shape(x0: layout.x0, x1: layout.x1, base: height / 2 + 0.62 * layout.radius,
                                     radius: layout.radius, window: layout.window, drift: 1, driftPhase: 0.7,
                                     sag: drawn == 82 ? 12 : 0, drawn: drawn, maxWidth: 2.3, minWidth: 0.25,
                                     smooth: smooth)
                    }
                    #expect(dense.canonicalDrawn == drawn)
                    for i in 0..<drawn {
                        let j = dense.index(forCanonical: i)
                        #expect(hypot(dense.points[j].x - original.points[i].x,
                                      dense.points[j].y - original.points[i].y) < 0.000001)
                        #expect(abs(dense.widths[j] - original.widths[i]) < 0.000001)
                    }
                    #expect(dense.drawn == dense.index(forCanonical: drawn - 1) + 1)
                    #expect(dense.positions.count <= OneStroke.count + 96)
                    #expect(dense.positions.prefix(8) == original.positions.prefix(8))
                    #expect(dense.positions.suffix(8) == original.positions.suffix(8))
                    if drawn == OneStroke.count {
                        let lead = 0.5 - layout.window / 2, end = 0.5 + layout.window / 2
                        #expect(dense.positions.filter { $0 >= lead && $0 <= end }.count >= 46)
                    }
                }
            }
        }
    }

    @Test func reversalStartsAtCurrentPoseAndReduceMotionDoesNotReplayIt() {
        let m = StrandMotion()
        let start = Date()
        let idle = m.advance(to: start, stage: .idle, parted: false, animated: true)
        #expect(idle.reveal == 0)
        let startsWriting = m.advance(to: start, stage: .weaving, parted: false, animated: true)
        #expect(startsWriting.reveal == 0)
        #expect(OneStroke.visiblePoints(reveal: startsWriting.reveal, writing: true) < 5)
        let now = start.addingTimeInterval(0.7)
        let before = m.advance(to: now, stage: .weaving, parted: false, animated: true)
        let after = m.advance(to: now, stage: .idle, parted: false, animated: true)
        #expect(before.tension > 0 && after.tension == before.tension)
        #expect(before.reveal > 0 && before.reveal < 1 && after.reveal == before.reveal)
        let still = m.advance(to: now, stage: .woven, parted: false, animated: false)
        #expect(still.tension == 1 && still.glint == 0)
        #expect(m.advance(to: now, stage: .woven, parted: false, animated: true).tension == 1)
    }

    @Test func sharedConnectionPresentationDistinguishesProbeAndSession() {
        func state(_ core: MacConnectionState = .localProxy, latency: ExitLatency = .unknown,
                   preparing: Bool = false, owns: Bool = true, busy: Bool = false, locked: Bool = false,
                   vault: Bool = true, available: Bool = true, loading: Bool = false,
                   subscribed: Bool = true, issue: String? = nil) -> ConnectionPresentation {
            ConnectionPresentation(state: core, latency: latency, preparing: preparing, ownsSession: owns,
                                   managerBusy: busy, locked: locked, vaultLoaded: vault, coreAvailable: available,
                                   nodeCacheLoading: loading, hasSubscription: subscribed, selectionIssue: issue)
        }
        for transport: MacConnectionState in [.localProxy, .tun] {
            for (latency, headline) in [(ExitLatency.unknown, "已连接 · 待验证"), (.measuring, "已连接 · 检测中"),
                                        (.failed, "已连接 · 检测失败"), (.milliseconds(42), "已连接")] {
                let projection = state(transport, latency: latency)
                #expect(projection.state == transport && projection.canStop && projection.canToggle)
                #expect(projection.headline == headline)
                let display = HomeDisplay(state: transport, reading: LiveReading(latency: latency))
                #expect(display.headline == projection.headline && display.connectionNote == projection.note)
                #expect(display.unreachable == (latency == .failed))
                if let note = projection.note {
                    for language in WeaveLanguage.allCases where language != .zhHans {
                        #expect(Localization.translate(headline, to: language) != headline)
                        #expect(Localization.translate(note, to: language) != note)
                    }
                }
            }
        }
        let cancelling = state(.stopped, preparing: true, owns: false, subscribed: false, issue: "test")
        #expect(cancelling.state == .starting && cancelling.action == "取消连接" && cancelling.canToggle)
        #expect(!state(.localProxy, busy: true).canToggle)
        #expect(!state(.localProxy, locked: true).canToggle)
        #expect(!state(.stopping).canToggle)
        #expect(state(.localProxy, issue: "test").canToggle)
        #expect(!state(.stopped, owns: false, vault: false).canToggle)
        #expect(!state(.stopped, owns: false, available: false).canToggle)
        #expect(!state(.stopped, owns: false, loading: true).canToggle)
        #expect(!state(.stopped, owns: false, subscribed: false).canToggle)
        #expect(state(.stopped, owns: false, issue: "test").disabledReason == "test")
        #expect(state(.stopped, owns: false).action == "连接")
    }

    @Test func readingsAreShortAndReadable() {
        #expect(HomeDisplay.rate(512) == "512 B/s")
        #expect(HomeDisplay.rate(218 * 1024) == "218 KB/s")
        #expect(HomeDisplay.rate(3_565_158) == "3.4 MB/s")
        #expect(HomeDisplay.duration(1457) == "00:24:17")
    }

    // Verify the real SwiftUI raster against the Android centreline on both Retina scales.
    // Points around the crossing's intentional underpass clearance are excluded from the
    // continuity count; the actual overpass is sampled separately at its centre.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func cycloidHasInkAlongConnectedPath() throws {
        let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let prior = WeavePalette.current
        defer { WeavePalette.current = prior }
        WeavePalette.current = .light
        for width in [320, 620, 1080] {
            let layout = OneStroke.layout(width: CGFloat(width), height: 180)
            let stroke = OneStroke()
            stroke.shape(x0: layout.x0, x1: layout.x1, base: 90 + 0.62 * layout.radius, radius: layout.radius,
                         window: layout.window, drift: 1, driftPhase: 0, maxWidth: 2.3, minWidth: 0.25, smooth: true)
            let q = try #require(OneStroke.crossing(span: (layout.x1 - layout.x0) * layout.window, radius: layout.radius))
            let over = OneStroke.overpassIndex(window: layout.window, crossing: q)
            let under = OneStroke.count - 1 - over
            for scale in [1, 2] {
                for parted in [false, true] {
                    let view = WeaveStrands(stage: .woven, parted: parted, active: false)
                        .frame(width: CGFloat(width), height: 180).background(Color.white)
                        .environment(\.colorScheme, .light)
                    let renderer = ImageRenderer(content: view)
                    renderer.scale = CGFloat(scale)
                    let bitmap = NSBitmapImageRep(cgImage: try #require(renderer.cgImage))
                    #expect(bitmap.pixelsWide == width * scale && bitmap.pixelsHigh == 180 * scale)
                    let file = directory.appendingPathComponent("cycloid-\(width)-\(parted ? "probe-failed" : "connected")-\(scale)x.png")
                    try #require(bitmap.representation(using: .png, properties: [:])).write(to: file)
                    func hasInk(at p: CGPoint) -> Bool {
                        let x = Int((p.x * CGFloat(scale)).rounded()), y = Int((p.y * CGFloat(scale)).rounded())
                        for dx in -scale...scale {
                            for dy in -scale...scale where (0..<bitmap.pixelsWide).contains(x + dx) && (0..<bitmap.pixelsHigh).contains(y + dy) {
                                if let c = bitmap.colorAt(x: x + dx, y: y + dy)?.usingColorSpace(.sRGB),
                                   min(c.redComponent, c.greenComponent, c.blueComponent) < 0.76 { return true }
                            }
                        }
                        return false
                    }
                    let expected = (12..<(parted ? 74 : 149)).filter { abs($0 - under) > 3 }
                    let hit = expected.filter { hasInk(at: stroke.points[stroke.index(forCanonical: $0)]) }.count
                    print("Cycloid coverage \(file.lastPathComponent) \(hit)/\(expected.count)")
                    #expect(hit == expected.count)
                    if !parted { #expect(hasInk(at: stroke.points[stroke.index(forCanonical: over)])) }
                }
            }
        }
    }

    /// Sample the actual composited NSHostingView, including an interrupted
    /// transition. Never record another window, the desktop or a user's library.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func nativeMotion() throws {
        _ = NSApplication.shared
        let dir = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let prior = WeavePalette.current
        WeavePalette.current = .light
        defer { WeavePalette.current = prior }
        let rect = NSRect(x: 0, y: 0, width: 620, height: 180)
        let window = NSWindow(contentRect: rect, styleMask: [.borderless], backing: .buffered, defer: false)
        window.appearance = NSAppearance(named: .aqua)
        func strands(_ stage: WeaveStage, _ parted: Bool) -> some View {
            WeaveStrands(stage: stage, parted: parted).frame(width: 620, height: 180).background(Color.white)
        }
        let host = NSHostingView(rootView: strands(.idle, false))
        host.frame = rect
        window.contentView = host
        window.center()
        window.makeKeyAndOrderFront(nil)
        defer { window.orderOut(nil) }
        let stages: [(WeaveStage, Bool, Int)] = [(.idle,false,5),(.weaving,false,16),(.woven,false,22),
            (.woven,true,15),(.idle,false,7),(.weaving,false,6),(.frayed,false,20),(.idle,false,19)]
        let file = dir.appendingPathComponent("native-window.gif")
        let encoder = try #require(CGImageDestinationCreateWithURL(file as CFURL, "com.compuserve.gif" as CFString,
            stages.reduce(0) { $0 + $1.2 }, nil))
        CGImageDestinationSetProperties(encoder, [kCGImagePropertyGIFDictionary:[kCGImagePropertyGIFLoopCount:0]] as CFDictionary)
        var frames = Set<SHA256.Digest>()
        var frame = 0
        let start = Date()
        var at = start
        var csv = "t,stage,parted\n"
        for (stage, parted, count) in stages {
            host.rootView = strands(stage, parted)
            for _ in 0..<count {
                at = at.addingTimeInterval(0.10)
                RunLoop.current.run(until: at)
                try autoreleasepool {
                    host.layoutSubtreeIfNeeded()
                    let bitmap = try #require(host.bitmapImageRepForCachingDisplay(in: host.bounds))
                    host.cacheDisplay(in: host.bounds, to: bitmap)
                    csv += "\(Date().timeIntervalSince(start)),\(stage),\(parted)\n"
                    let image = try #require(bitmap.cgImage)
                    let bytes = try #require(bitmap.representation(using: .png, properties: [:]))
                    frames.insert(SHA256.hash(data: bytes))
                    if [12, 38, 55, 67, 87].contains(frame) {
                        try bytes.write(to: dir.appendingPathComponent("frame-\(frame).png"))
                    }
                    frame += 1
                    CGImageDestinationAddImage(encoder, image, [kCGImagePropertyGIFDictionary:[kCGImagePropertyGIFDelayTime:0.10]] as CFDictionary)
                }
            }
        }
        #expect(CGImageDestinationFinalize(encoder))
        try csv.write(to: dir.appendingPathComponent("motion.csv"), atomically: true, encoding: .utf8)
        print("DISTINCT frames", frames.count, "reduce-motion", NSWorkspace.shared.accessibilityDisplayShouldReduceMotion)
        // A reduce-motion host may draw one static frame per state.
        #expect(frames.count > (NSWorkspace.shared.accessibilityDisplayShouldReduceMotion ? 2 : 20))
    }

    /// A real native Canvas rendering of the exact production motion and paint
    /// functions at deterministic instants, independent of the hosted OS's
    /// Reduce Motion preference. The live nativeMotion test above is retained.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func deterministicNativeMotionReplay() throws {
        let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let prior = WeavePalette.current
        defer { WeavePalette.current = prior }
        WeavePalette.current = .light
        let start = Date(timeIntervalSince1970: 1000)
        let motion = StrandMotion()
        motion.wake(for: 7, at: start)
        let stages: [(WeaveStage, Bool, Int)] = [(.idle, false, 4), (.weaving, false, 35), (.woven, false, 24),
            (.woven, true, 14), (.idle, false, 10), (.weaving, false, 8), (.frayed, false, 28)]
        let file = directory.appendingPathComponent("native-normal-motion-replay.gif")
        let encoder = try #require(CGImageDestinationCreateWithURL(file as CFURL, "com.compuserve.gif" as CFString,
            stages.reduce(0) { $0 + $1.2 }, nil))
        CGImageDestinationSetProperties(encoder, [kCGImagePropertyGIFDictionary:[kCGImagePropertyGIFLoopCount:0]] as CFDictionary)
        var distinct = Set<SHA256.Digest>()
        var frame = 0
        var csv = "frame,stage,parted,reveal,tension,fray,clock,pull\n"
        for (stage, parted, count) in stages {
            for local in 0..<count {
                let date = start.addingTimeInterval(Double(frame) * 0.05)
                let values = motion.advance(to: date, stage: stage, parted: parted, animated: true, traffic: 218 * 1024)
                if stage == .weaving && frame == 4 { #expect(values.reveal == 0) }
                if stage == .woven && local == count - 1 { #expect(values.reveal > 0.98 && values.tension > 0.9) }
                #expect(values.reveal.isFinite && values.tension.isFinite && motion.clock.isFinite)
                let stroke = motion.stroke
                let renderer = WeaveStrands(stage: stage, parted: parted, active: false)
                let clock = motion.clock
                let canvas = Canvas { context, size in
                    renderer.draw(context, size, values, clock: clock, stroke: stroke)
                }.frame(width: 620, height: 180).background(Color.white)
                let actual = ImageRenderer(content: canvas)
                let image = try #require(actual.cgImage)
                let bitmap = NSBitmapImageRep(cgImage: image)
                let bytes = try #require(bitmap.representation(using: .png, properties: [:]))
                distinct.insert(SHA256.hash(data: bytes))
                if [8, 20, 41, 59, 74, 90, 118].contains(frame) {
                    try bytes.write(to: directory.appendingPathComponent("normal-replay-\(frame).png"))
                }
                csv += "\(frame),\(stage),\(parted),\(values.reveal),\(values.tension),\(values.fray),\(clock),\(values.pull)\n"
                CGImageDestinationAddImage(encoder, image, [kCGImagePropertyGIFDictionary:[kCGImagePropertyGIFDelayTime:0.05]] as CFDictionary)
                frame += 1
            }
        }
        #expect(CGImageDestinationFinalize(encoder))
        try csv.write(to: directory.appendingPathComponent("normal-motion-replay.csv"), atomically: true, encoding: .utf8)
        print("DETERMINISTIC NORMAL MOTION frames", frame, "distinct", distinct.count)
        #expect(distinct.count > 40)
    }

    /// Writes the home screen's main states as pictures for review, when a directory is named.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func snapshots() async throws {
        let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let subscription = MacSubscription(id: UUID(), name: "示例订阅", source: "", payload: "", nodeCount: 12,
                                           updatedAt: .distantPast)
        var idle = HomeDisplay(message: "尚未连接", subscriptions: [subscription],
                               selectedSubscriptionID: subscription.id, canToggle: true)
        var connected = idle
        connected.state = .tun
        connected.canStop = true
        connected.since = Date(timeIntervalSinceNow: -1457)
        connected.selectedNode = "香港 01"
        connected.reading.latency = .milliseconds(46)
        for value in [20, 28, 24, 40, 36, 62, 50, 74, 58, 50, 66, 90, 72, 60, 64, 48, 55, 70, 52, 60] {
            connected.reading.record(upload: 218 * 1024, download: value * 58_000)
        }
        var failed = idle
        failed.state = .failed
        failed.message = "TUN 启动失败 · 请先在设置中安装 TUN 服务"
        failed.needsService = true
        idle.useTun = true
        var connecting = idle
        connecting.state = .starting
        connecting.message = "正在通过已授权服务建立双栈 TUN"
        connecting.canStop = true
        var unverified = connected
        unverified.reading.latency = .unknown
        var probeFailed = connected
        probeFailed.reading.latency = .failed
        var checking = connected
        checking.reading.latency = .measuring
        var preparing = idle
        preparing.canToggle = false
        preparing.disabledReason = "正在准备节点"
        for (name, display, size) in [("connected", connected, NSSize(width: 1080, height: 720)),
                                      ("idle", idle, NSSize(width: 1080, height: 720)),
                                      ("connecting", connecting, NSSize(width: 900, height: 620)),
                                      ("failed", failed, NSSize(width: 900, height: 620)),
                                      ("connected-unverified", unverified, NSSize(width: 900, height: 620)),
                                      ("connected-probe-failed", probeFailed, NSSize(width: 900, height: 620)),
                                      ("connected-checking", checking, NSSize(width: 900, height: 620)),
                                      ("preparing-nodes", preparing, NSSize(width: 900, height: 620))] {
            for appearance in [NSAppearance.Name.aqua, .darkAqua] {
                try await render(WeaveShell(destination: .constant(.connection)) {
                    // The window's toolbar takes this much above the page.
                    HomeScreen(display: display, active: false).padding(.top, 52)
                },
                           size: size, appearance: appearance,
                           to: directory.appendingPathComponent("\(name)-\(appearance == .aqua ? "light" : "dark").png"))
            }
        }
        // The button and its ring in every state, at three times their size.
        for palette in [WeavePalette.system, .sunrise] {
            WeavePalette.current = palette
            for appearance in [NSAppearance.Name.aqua, .darkAqua] {
                let states = [idle, connecting, connected, failed].map { HomeScreen(display: $0, active: false) }
                try await render(HStack(spacing: 24) { ForEach(states.indices, id: \.self) { states[$0].power } }
                    .padding(6).weaveRaised(radius: 38).scaleEffect(3).frame(width: 1120, height: 260).background(Color.weaveCanvas),
                    size: NSSize(width: 1120, height: 260), appearance: appearance,
                    to: directory.appendingPathComponent("power-\(palette)-\(appearance == .aqua ? "light" : "dark").png"))
            }
        }
        for palette in [WeavePalette.sunrise, .waterLilies, .poppy, .twilight] {
            WeavePalette.current = palette
            for appearance in [NSAppearance.Name.aqua, .darkAqua] {
                let mode = appearance == .aqua ? "light" : "dark"
                try await render(WeaveShell(destination: .constant(.connection)) {
                    HomeScreen(display: appearance == .aqua ? connected : idle, active: false).padding(.top, 52)
                }, size: NSSize(width: 1080, height: 720), appearance: appearance,
                           to: directory.appendingPathComponent("painted-\(palette)-\(mode).png"))
            }
        }
        WeavePalette.current = .sunrise
        try await render(WeaveShell(destination: .constant(.connection)) {
            HomeScreen(display: failed, active: false).padding(.top, 52)
        }, size: NSSize(width: 1440, height: 900), appearance: .aqua, to: directory.appendingPathComponent("painted-failed-wide.png"))
        WeavePalette.current = .system
        defer { Localization.current = .zhHans }
        for palette in [WeavePalette.light, .dark, .whiteGreen, .paper] {
            WeavePalette.current = palette
            try await render(WeaveShell(destination: .constant(.connection)) {
                HomeScreen(display: connected, active: false).padding(.top, 52)
            }, size: NSSize(width: 900, height: 620), appearance: palette.appearance ?? .aqua,
                       to: directory.appendingPathComponent("solid-\(palette).png"))
        }
        WeavePalette.current = .system
        for language in WeaveLanguage.allCases {
            Localization.current = language
            try await render(WeaveShell(destination: .constant(.connection)) {
                HomeScreen(display: connected, active: false).padding(.top, 52)
                    .environment(\.dynamicTypeSize, .xxLarge)
                    .environment(\.layoutDirection, language == .ar ? .rightToLeft : .leftToRight)
            }, size: NSSize(width: 900, height: 620), appearance: .aqua,
                       to: directory.appendingPathComponent("connected-\(language.rawValue).png"))
        }
    }

    /// The other pages with some content, so their layout can be reviewed without a Mac.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func pageSnapshots() async throws {
        let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let scratch = FileManager.default.temporaryDirectory.appendingPathComponent("WeavePages-\(UUID())")
        let suite = "WeavePages.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: scratch)
            Localization.current = .zhHans
        }
        let vault = SubscriptionVault(directory: scratch, keyStore: MemoryKey())
        try await vault.importTransfer(["示例订阅", "备用订阅"].map {
            TransferSubscription(name: $0, source: "https://example.invalid/sub",
                                 payload: "proxies: [{name: '香港 01', type: http, server: example.invalid, port: 9}]")
        })
        let proxy = SystemProxyManager(transactionURL: scratch.appendingPathComponent("proxy.json"), runCommand: { _, _ in
            throw WeaveMacError.message("No system commands expected")
        })
        let model = AppModel(vault: vault, core: MihomoController(systemProxy: proxy), defaults: defaults)
        try await render(MiniStatus(model: model), size: NSSize(width: 328, height: 190), appearance: .aqua,
                   to: directory.appendingPathComponent("mini.png"))
        defaults.set(true, forKey: "weave.macos.app-lock")
        let locked = AppModel(vault: vault, core: MihomoController(systemProxy: proxy), defaults: defaults)
        #expect(locked.preferences.locked)
        try await render(MiniStatus(model: locked), size: NSSize(width: 328, height: 190), appearance: .darkAqua,
                   to: directory.appendingPathComponent("mini-locked.png"))
        defaults.set(false, forKey: "weave.macos.app-lock")
        let first = vault.subscriptions[0].id, second = vault.subscriptions[1].id
        model.updateRouting { (settings: inout RoutingSettings) in
            settings.apps = [AppRule(path: "/Applications/Safari.app", name: "Safari", exit: .direct)]
            settings.services = ["ai": ExitChoice.auto(second), "streaming": ExitChoice.node(first, "香港 01")]
            settings.rules = [LocalRule(kind: .suffix, value: "example.com", exit: .direct),
                              LocalRule(kind: .cidr, value: "203.0.113.0/24", exit: .reject)]
        }
        for language in [WeaveLanguage.zhHans, .en, .de, .ar] {
            Localization.current = language
            model.preferences.language = language
            let pages: [(MacDestination, AnyView)] = [
                (.routes, AnyView(RoutesView())),
                (.subscriptions, AnyView(SubscriptionsView(addSubscription: {}))),
                (.diagnostics, AnyView(DiagnosticsView(active: false))),
                (.transfer, AnyView(TransferView())),
                (.settings, AnyView(SettingsView())),
            ]
            for (destination, page) in pages {
                for appearance in language == .zhHans ? [NSAppearance.Name.aqua, .darkAqua] : [.aqua] {
                    let height: CGFloat = destination == .routes ? 1500 : destination == .settings ? 1000 : 720
                    try await render(WeaveShell(destination: .constant(destination)) { page.padding(.top, 52) }
                        .environment(\.layoutDirection, language == .ar ? .rightToLeft : .leftToRight)
                        .environmentObject(model).environmentObject(vault),
                        size: NSSize(width: 1080, height: height), appearance: appearance,
                        to: directory.appendingPathComponent(
                            "\(destination)-\(language.rawValue)-\(appearance == .aqua ? "light" : "dark").png"))
                }
            }
        }
        Localization.current = .zhHans
        model.preferences.language = .zhHans
        defer { WeavePalette.current = .system }
        for (name, tab) in [("connection", SettingsView.Tab.connection), ("network", .network), ("about", .about)] {
            try await render(WeaveShell(destination: .constant(.settings), showUpdate: {}) {
                SettingsView(tab: .constant(tab)).padding(.top, 52)
            }.environmentObject(model).environmentObject(vault),
                size: NSSize(width: 1080, height: 860), appearance: .aqua,
                to: directory.appendingPathComponent("tab-\(name).png"))
        }
        let found = NetworkCheck.Exit(ipv4: "203.0.113.24", ipv6: nil, country: "新加坡", city: "Singapore", network: "Example Networks")
        var answers: [String: NetworkCheck.SiteResult] = [:]
        for (index, site) in NetworkCheck.sites.enumerated() {
            answers[site.id] = index == 3 ? .limited(status: 403) : index == 4 ? .unreachable : .reachable(milliseconds: 86 + index * 90, country: nil)
        }
        for appearance in [NSAppearance.Name.aqua, .darkAqua] {
            try await render(WeaveShell(destination: .constant(.diagnostics)) {
                WeavePage {
                    PageHeader(title: "检测")
                    NetworkCheckView(exit: found, names: true, sites: answers)
                }.padding(.top, 52)
            }.environmentObject(model), size: NSSize(width: 1080, height: 720), appearance: appearance,
                to: directory.appendingPathComponent("checked-\(appearance == .aqua ? "light" : "dark").png"))
        }
        let sheets: [(String, CGFloat, AnyView)] = [
            ("add", 480, AnyView(DirectSubscriptionImportSheet())),
            ("edit", 680, AnyView(SubscriptionEditorSheet(subscription: vault.subscriptions[0]))),
            ("options", 440, AnyView(SubscriptionOptionsSheet(subscription: vault.subscriptions[0]))),
            ("nodes", 500, AnyView(NodeSheet(subscription: vault.subscriptions[0]))),
            ("account", 380, AnyView(ProfileAccountSheet())),
            ("guide", 520, AnyView(PermissionGuide())),
            ("update", 440, AnyView(UpdateSheet(version: "0.5.0") {})),
        ]
        for (name, width, sheet) in sheets {
            for appearance in [NSAppearance.Name.aqua, .darkAqua] {
                try await render(sheet.frame(maxHeight: .infinity, alignment: .top).environmentObject(model).environmentObject(vault),
                                 size: NSSize(width: width, height: 560), appearance: appearance,
                                 to: directory.appendingPathComponent("sheet-\(name)-\(appearance == .aqua ? "light" : "dark").png"))
            }
        }
        let blank = AppModel(vault: SubscriptionVault(directory: scratch.appendingPathComponent("empty"), keyStore: MemoryKey()),
                             core: MihomoController(systemProxy: proxy), defaults: defaults)
        for (name, destination, page) in [("subscriptions", MacDestination.subscriptions, AnyView(SubscriptionsView(addSubscription: {}))),
                                          ("routes", .routes, AnyView(RoutesView()))] {
            try await render(WeaveShell(destination: .constant(destination)) { page.padding(.top, 52) }
                .environmentObject(blank).environmentObject(blank.vault),
                size: NSSize(width: 1080, height: 720), appearance: .aqua,
                to: directory.appendingPathComponent("empty-\(name).png"))
        }
        for palette in [WeavePalette.sunrise, .waterLilies, .poppy, .twilight] {
            WeavePalette.current = palette
            for appearance in palette == .twilight ? [NSAppearance.Name.aqua, .darkAqua] : [.aqua] {
                try await render(WeaveShell(destination: .constant(.settings)) { SettingsView().padding(.top, 52) }
                    .environment(\.weavePage, .settings).environmentObject(model).environmentObject(vault),
                    size: NSSize(width: 1080, height: 720), appearance: appearance,
                    to: directory.appendingPathComponent("painted-settings-\(palette)-\(appearance == .aqua ? "light" : "dark").png"))
            }
            try await render(WeaveShell(destination: .constant(.transfer)) { TransferView().padding(.top, 52) }
                .environment(\.weavePage, .transfer).environmentObject(model).environmentObject(vault),
                size: NSSize(width: 1080, height: 720), appearance: .aqua,
                to: directory.appendingPathComponent("painted-transfer-\(palette).png"))
        }
    }

    /// Actual native view of the same archive used by the controller;
    /// no fixture-only copy of its controls or history chart.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func trafficArchivePrivacySnapshots() async throws {
        let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"]))
        let scratch = FileManager.default.temporaryDirectory.appendingPathComponent("WeaveTrafficPictures-\(UUID())")
        let suite = "WeaveTrafficPictures.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: scratch)
            Localization.current = .zhHans
        }
        let store = TrafficStore(directory: scratch, defaults: defaults)
        let c = CoreConnection(id: "sample", host: "example.invalid", port: 443, network: "tcp",
            process: "/Applications/Safari.app/Contents/MacOS/Safari", exit: "香港 01",
            rule: "", upload: 2_000_000, download: 28_000_000, started: 1)
        store.recordSnapshot(totalUpload: 2_000_000, totalDownload: 28_000_000, connections: [c])
        #expect(!store.ledger.days.isEmpty)
        for (name, retention, language, appearance) in [
            ("active", TrafficRetention.days30, WeaveLanguage.zhHans, NSAppearance.Name.aqua),
            ("paused", .paused, .en, .darkAqua)
        ] {
            store.setRetention(retention)
            Localization.current = language
            try await render(WeaveShell(destination: .constant(.diagnostics)) {
                WeavePage { TrafficView(store: store) }.padding(.top, 52)
            }, size: NSSize(width: 1080, height: 940), appearance: appearance,
            to: directory.appendingPathComponent("traffic-privacy-\(name).png"))
        }
        #expect(!store.recording)
        #expect(!store.ledger.days.isEmpty)
    }

    /// A real public metadata read via the production lookup on a hosted Mac.
    /// The actual previous-client/native original signature gates remain separate.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func publicStaticMacFeedDoesNotRequireReleaseListAPI() async throws {
        let lookup = try await UpdateFeed.latest(above: AppVersion("0.0.0")!)
        #expect(lookup.source == .stable)
        let found = try #require(lookup.release)
        #expect(found.sha256.utf8.count == 64 && found.size > 0)
        print("ACTUAL_PUBLIC_MAC_STABLE", found.version, found.size, found.sha256)
    }

    private struct MemoryKey: SubscriptionKeyStore {
        func loadKey(createIfMissing: Bool) throws -> SymmetricKey { SymmetricKey(size: .bits256) }
    }

    private func render(_ view: some View, size: NSSize, appearance: NSAppearance.Name, to url: URL) async throws {
        _ = NSApplication.shared
        let window = NSWindow(contentRect: NSRect(origin: .zero, size: size), styleMask: [.borderless],
                              backing: .buffered, defer: false)
        window.isReleasedWhenClosed = false
        defer { window.contentView = nil; window.close(); MonetArt.release() }
        window.appearance = NSAppearance(named: appearance)
        // A static offscreen optical fixture explicitly awaits the real
        // production decoder; no screenshot of a temporary placeholder can
        // enter the visual baseline. Real interactive latency is measured
        // separately in the native app.
        if let art = WeavePalette.current.art {
            let width = MonetArt.decodeWidth(size: size, scale: window.backingScaleFactor)
            let decoded = await art.presentationImage(width: width)
            let image = try #require(decoded)
            #expect(CGFloat(image.width) >= width)
        }
        if url.lastPathComponent.contains("settings") {
            for art in MonetArt.allCases {
                let thumbnail = await art.previewImage()
                _ = try #require(thumbnail)
            }
        }
        let host = NSHostingView(rootView: view.frame(width: size.width, height: size.height))
        host.frame = NSRect(origin: .zero, size: size)
        window.contentView = host
        host.layoutSubtreeIfNeeded()
        try await Task.sleep(for: .milliseconds(500))
        host.layoutSubtreeIfNeeded()
        let bitmap = try #require(host.bitmapImageRepForCachingDisplay(in: host.bounds))
        host.cacheDisplay(in: host.bounds, to: bitmap)
        try #require(bitmap.representation(using: .png, properties: [:])).write(to: url)
    }

    @MainActor private final class QRVisibilityFixture: ObservableObject {
        @Published var shown = true
        @Published var value = "offline-synthetic-qr-first"
    }

    private struct HostedQRVisibilityFixture: View {
        @ObservedObject var fixture: QRVisibilityFixture
        let cache: QRCodeImageCache
        var body: some View {
            QRCodeView(value: fixture.value, cache: cache)
                .environment(\.pageShown, fixture.shown)
                .frame(width: 184, height: 184)
                .background(.white)
        }
    }

    /// An actual AppKit-hosted SwiftUI view, not a mock view or external
    /// desktop capture. Run with the existing native pictures job/environment.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["WEAVE_UI_SNAPSHOT_DIR"] != nil))
    func actualQrViewHiddenRetiresAndReopensOnlyCurrentImage() async throws {
        _ = NSApplication.shared
        let fixture = QRVisibilityFixture()
        var generated: [String] = []
        let cache = QRCodeImageCache { value in
            generated.append(value)
            return QRCodeView.generate(value)
        }
        let host = NSHostingView(rootView: HostedQRVisibilityFixture(fixture: fixture, cache: cache))
        let rect = NSRect(x: 0, y: 0, width: 184, height: 184)
        let window = NSWindow(contentRect: rect, styleMask: [.borderless], backing: .buffered, defer: false)
        window.isReleasedWhenClosed = false
        host.frame = rect
        window.contentView = host
        window.center()
        window.makeKeyAndOrderFront(nil)
        defer { window.contentView = nil; window.close() }

        @MainActor func awaitView(_ predicate: @MainActor () -> Bool) async throws {
            for _ in 0..<50 {
                host.layoutSubtreeIfNeeded()
                if predicate() { return }
                try await Task.sleep(for: .milliseconds(40))
            }
            #expect(predicate())
        }
        @MainActor func darkSamples() throws -> Int {
            host.layoutSubtreeIfNeeded()
            let bitmap = try #require(host.bitmapImageRepForCachingDisplay(in: host.bounds))
            host.cacheDisplay(in: host.bounds, to: bitmap)
            var count = 0
            for y in stride(from: 0, to: bitmap.pixelsHigh, by: 4) {
                for x in stride(from: 0, to: bitmap.pixelsWide, by: 4) {
                    guard let color = bitmap.colorAt(x: x, y: y)?.usingColorSpace(.deviceRGB) else { continue }
                    if color.alphaComponent > 0.9 && color.redComponent < 0.25 &&
                        color.greenComponent < 0.25 && color.blueComponent < 0.25 {
                        count += 1
                    }
                }
            }
            return count
        }

        try await awaitView { cache.hasImage && generated.count == 1 }
        let first = try darkSamples()
        #expect(first > 0)
        // Several genuine AppKit render passes at the same view identity.
        for _ in 0..<4 { _ = try darkSamples() }
        #expect(generated == ["offline-synthetic-qr-first"])

        fixture.shown = false
        try await awaitView { !cache.hasImage }
        fixture.value = "offline-synthetic-qr-second"
        // Await real hidden-view recomposition before checking the generator.
        try await Task.sleep(for: .milliseconds(160))
        let hidden = try darkSamples()
        #expect(hidden == 0)
        #expect(!cache.hasImage)
        #expect(generated == ["offline-synthetic-qr-first"])

        fixture.shown = true
        try await awaitView { cache.hasImage && generated.count == 2 }
        let restored = try darkSamples()
        #expect(restored > 0)
        #expect(generated == ["offline-synthetic-qr-first", "offline-synthetic-qr-second"])
        print("WEAVE_QR_NATIVE_HOST generation_calls=2 visible_dark_samples=\(first) hidden_dark_samples=\(hidden) reopened_dark_samples=\(restored)")
    }
}


/// Actual Foundation localized query behavior and the production display-name
/// normalization, with the former exact matcher as an independent oracle.
@Suite("Home node search") @MainActor
struct HomeNodeSearchTests {
    private func previous(_ nodes: [String], aliases: [String: String], query: String,
                          displayLabel: (String) -> String = ClashNodeNames.display) -> [String] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nodes }
        return nodes.filter { node in
            (aliases[node] ?? displayLabel(node)).localizedCaseInsensitiveContains(trimmed)
                || displayLabel(node).localizedCaseInsensitiveContains(trimmed)
        }
    }

    @Test func actualLocalizedQueryPreservesAliasOriginalNamesOrderAndRawIDs() {
        let nodes = ["🇯🇵 東京 Alpha", "  Beta  ", "\\u1F1EFGamma", "🇺🇸 Café", "Istanbul", "", "dup", "dup"]
        let maps: [[String: String]] = [
            [:],
            [nodes[0]: "备用", nodes[1]: "", nodes[2]: "Alias Gamma", "dup": "重复"],
            [nodes[3]: "Café别名", nodes[4]: "İstanbul", "missing": "irrelevant", "": "空"]
        ]
        let queries = ["", " \n ", "東京", "alpha", " ALPHA ", "备用", "beta", "gamma", "alias",
                       "CAFÉ", "cafe", "istanbul", "İstanbul", "未命名节点", "空", "dup", "重复", "no match"]
        var cases = 0
        for roster in [nodes, Array(nodes.reversed()), []] {
            for aliases in maps {
                for query in queries {
                    #expect(HomeNodeSearch.matching(roster, aliases: aliases, query: query) ==
                            previous(roster, aliases: aliases, query: query))
                    for name in roster {
                        #expect(HomeNodeSearch.label(name, aliases: aliases) == (aliases[name] ?? ClashNodeNames.display(name)))
                    }
                    cases += 1
                }
            }
        }
        #expect(HomeNodeSearch.matching(nodes, aliases: maps[1], query: "重复") == ["dup", "dup"])
        #expect(HomeNodeSearch.matching(nodes, aliases: maps[1], query: "alpha") == [nodes[0]])
        #expect(HomeNodeSearch.matching(nodes, aliases: maps[1], query: "备用") == [nodes[0]])
        #expect(cases == 162)
        print("WEAVE_HOME_QUERY_EQUIVALENT cases=\(cases) native-localized-alias-original-order-raw-id")
    }

    @Test func actualLabelWorkIsNotRepeatedOrCached() {
        let names = (0..<600).map { "🇯🇵 Synthetic node \($0)" }
        var oldCalls = 0, newCalls = 0
        func oldLabel(_ value: String) -> String { oldCalls += 1; return ClashNodeNames.display(value) }
        func newLabel(_ value: String) -> String { newCalls += 1; return ClashNodeNames.display(value) }
        let miss = "no matching result"
        #expect(previous(names, aliases: [:], query: miss, displayLabel: oldLabel).isEmpty)
        #expect(HomeNodeSearch.matching(names, aliases: [:], query: miss, displayLabel: newLabel).isEmpty)
        #expect(oldCalls == 1200 && newCalls == 600)
        let missOld = oldCalls, missNew = newCalls
        let aliases = Dictionary(uniqueKeysWithValues: names.prefix(200).map { ($0, "Match") } +
            names.dropFirst(200).prefix(200).map { ($0, "Other") })
        oldCalls = 0; newCalls = 0
        let before = previous(names, aliases: aliases, query: "match", displayLabel: oldLabel)
        let after = HomeNodeSearch.matching(names, aliases: aliases, query: "match", displayLabel: newLabel)
        #expect(after == before && after == Array(names.prefix(200)))
        #expect(oldCalls == 600 && newCalls == 400)
        let mixedOld = oldCalls, mixedNew = newCalls
        oldCalls = 0; newCalls = 0
        #expect(previous(names, aliases: aliases, query: " \n", displayLabel: oldLabel) == names)
        #expect(HomeNodeSearch.matching(names, aliases: aliases, query: " \n", displayLabel: newLabel) == names)
        #expect(oldCalls == 0 && newCalls == 0)
        print("WEAVE_HOME_QUERY_LABEL_WORK names=600 missOld=\(missOld) missNew=\(missNew) mixedOld=\(mixedOld) mixedNew=\(mixedNew) empty=\(newCalls)")
    }
}
