import AppKit
import CryptoKit
import ImageIO
import SwiftUI

@main @MainActor struct Record {
    static func main() throws {
        _ = NSApplication.shared
        let dir = URL(fileURLWithPath: CommandLine.arguments[1])
        WeavePalette.current = .light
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
        let file = dir.appendingPathComponent("motion.gif")
        let encoder = CGImageDestinationCreateWithURL(file as CFURL, "com.compuserve.gif" as CFString,
            stages.reduce(0) { $0 + $1.2 }, nil)!
        CGImageDestinationSetProperties(encoder, [kCGImagePropertyGIFDictionary:[kCGImagePropertyGIFLoopCount:0]] as CFDictionary)
        var frames = Set<SHA256.Digest>()
        let start = Date()
        var at = start
        var csv = "t,stage,parted\n"
        for (stage, parted, count) in stages {
            host.rootView = strands(stage, parted)
            for _ in 0..<count {
                at = at.addingTimeInterval(0.10)
                RunLoop.current.run(until: at)
                autoreleasepool {
                    host.layoutSubtreeIfNeeded()
                    let bitmap = host.bitmapImageRepForCachingDisplay(in: host.bounds)!
                    host.cacheDisplay(in: host.bounds, to: bitmap)
                    csv += "\(Date().timeIntervalSince(start)),\(stage),\(parted)\n"
                    let image = bitmap.cgImage!
                    frames.insert(SHA256.hash(data: bitmap.representation(using: .png, properties: [:])!))
                    CGImageDestinationAddImage(encoder, image, [kCGImagePropertyGIFDictionary:[kCGImagePropertyGIFDelayTime:0.10]] as CFDictionary)
                }
            }
        }
        precondition(CGImageDestinationFinalize(encoder))
        try csv.write(to: dir.appendingPathComponent("motion.csv"), atomically: true, encoding: .utf8)
        print("DISTINCT frames", frames.count, "reduce-motion", NSWorkspace.shared.accessibilityDisplayShouldReduceMotion)
        print("MOTION-TIMES", Data(csv.utf8).base64EncodedString())
        precondition(frames.count > 20 && !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion)
    }
}
