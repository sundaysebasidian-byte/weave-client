import AppKit
import ApplicationServices
import CoreGraphics
let action = CommandLine.arguments[1]
if action == "environment" {
    print("screen-scale", NSScreen.main?.backingScaleFactor ?? 0, "reduce-motion", NSWorkspace.shared.accessibilityDisplayShouldReduceMotion)
    exit(0)
}
if action == "capture-access" { print(CGPreflightScreenCaptureAccess()); exit(0) }
if action == "trusted" { print(AXIsProcessTrusted()); exit(0) }
guard let app = NSRunningApplication.runningApplications(withBundleIdentifier: "io.weave.client.macos").first else { exit(1) }
if action == "quit" { exit(app.terminate() ? 0 : 2) }
if action == "active" {
    app.activate(options: [.activateAllWindows])
    exit(0)
}
let windows = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as? [[String: Any]] ?? []
for w in windows where (w[kCGWindowOwnerPID as String] as? NSNumber)?.int32Value == app.processIdentifier {
    if let rect = w[kCGWindowBounds as String] as? [String: Double],
       let width = rect["Width"], let height = rect["Height"], width > 200 && height > 60 {
        print(Int(width), Int(height), w[kCGWindowNumber as String] as? Int ?? -1)
    }
}
