import AppKit
import ApplicationServices
import CoreGraphics
import Foundation
let env = ProcessInfo.processInfo.environment
guard env["GITHUB_ACTIONS"] == "true", env["RUNNER_ENVIRONMENT"] == "github-hosted",
      env["GITHUB_REPOSITORY_ID"] == "1335945585", CommandLine.arguments.count == 2,
      let owned = env["WEAVE_QA_OWNED_APP"] else { exit(64) }
let action = CommandLine.arguments[1]
if action == "environment" {
    print("screen-scale", NSScreen.main?.backingScaleFactor ?? 0, "reduce-motion", NSWorkspace.shared.accessibilityDisplayShouldReduceMotion)
    exit(0)
}
if action == "capture-access" { print(CGPreflightScreenCaptureAccess()); exit(0) }
if action == "trusted" { print(AXIsProcessTrusted()); exit(0) }
let candidates = NSRunningApplication.runningApplications(withBundleIdentifier: "io.weave.client.macos")
if action == "owned-census" {
    let exact = URL(fileURLWithPath: owned).resolvingSymlinksInPath().path
    let live = candidates.filter { !$0.isTerminated }
    let ownedPIDs = live.filter { $0.bundleURL?.resolvingSymlinksInPath().path == exact }.map(\.processIdentifier)
    let data = try! JSONSerialization.data(withJSONObject: [
        "matchingCount": live.count, "ownedPIDs": ownedPIDs.sorted()
    ], options: [.sortedKeys])
    print(String(decoding: data, as: UTF8.self)); exit(0)
}
guard candidates.count == 1, let app = candidates.first,
      app.bundleURL?.resolvingSymlinksInPath().path == URL(fileURLWithPath: owned).resolvingSymlinksInPath().path
else { exit(1) }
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
