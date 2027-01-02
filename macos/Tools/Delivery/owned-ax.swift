import AppKit
import ApplicationServices
import Foundation

// Isolated hosted QA only. Never offers, requests or changes accessibility permissions.
let env = ProcessInfo.processInfo.environment
guard env["GITHUB_ACTIONS"] == "true", env["RUNNER_ENVIRONMENT"] == "github-hosted",
      env["GITHUB_REPOSITORY_ID"] == "1335945585", CommandLine.arguments.count == 4,
      let pid = Int32(CommandLine.arguments[1]), pid > 0,
      let temporary = env["RUNNER_TEMP"] else { exit(64) }
let ownedPath = URL(fileURLWithPath: CommandLine.arguments[2]).resolvingSymlinksInPath()
let rootURL = URL(fileURLWithPath: temporary).resolvingSymlinksInPath()
guard ownedPath.lastPathComponent == "Weave.app",
      ownedPath.deletingLastPathComponent().deletingLastPathComponent().path == rootURL.path else { exit(65) }
let operation = CommandLine.arguments[3]
let labels: Set<String>
switch operation {
case "install": labels = ["重启并安装", "Restart and install"]
case "settings": labels = ["设置", "Settings", "weave.navigation.settings"]
case "about": labels = ["关于", "About"]
case "check": labels = ["检查更新", "Check for updates"]
case "observe": labels = ["重启并安装", "Restart and install", "检查更新", "Check for updates"]
default: exit(64)
}
guard AXIsProcessTrusted() else { print("ACCESSIBILITY_UNAVAILABLE"); exit(66) }
guard let app = NSRunningApplication(processIdentifier: pid),
      !app.isTerminated, app.bundleIdentifier == "io.weave.client.macos",
      app.bundleURL?.resolvingSymlinksInPath().path == ownedPath.path,
      NSRunningApplication.runningApplications(withBundleIdentifier: "io.weave.client.macos").map(\.processIdentifier) == [pid] else {
    print("OWNED_PROCESS_MISMATCH"); exit(67)
}
app.activate(options: [.activateAllWindows])
Thread.sleep(forTimeInterval: 0.2)
guard NSWorkspace.shared.frontmostApplication?.processIdentifier == pid else {
    print("OWNED_WINDOW_NOT_FRONTMOST"); exit(67)
}
let root = AXUIElementCreateApplication(pid)
AXUIElementSetMessagingTimeout(root, 2)
func value(_ e: AXUIElement, _ name: String) -> CFTypeRef? {
    var result: CFTypeRef?
    return AXUIElementCopyAttributeValue(e, name as CFString, &result) == .success ? result : nil
}
func own(_ e: AXUIElement) -> Bool {
    var p: pid_t = 0
    return AXUIElementGetPid(e, &p) == .success && p == pid
}
func frame(_ element: AXUIElement) -> CGRect? {
    guard let rawPoint = value(element, kAXPositionAttribute),
          let rawSize = value(element, kAXSizeAttribute),
          CFGetTypeID(rawPoint) == AXValueGetTypeID(), CFGetTypeID(rawSize) == AXValueGetTypeID()
    else { return nil }
    var point = CGPoint.zero, size = CGSize.zero
    guard AXValueGetValue(unsafeBitCast(rawPoint, to: AXValue.self), .cgPoint, &point),
          AXValueGetValue(unsafeBitCast(rawSize, to: AXValue.self), .cgSize, &size),
          size.width > 0, size.height > 0 else { return nil }
    return CGRect(origin: point, size: size)
}
func labelsMatch(_ e: AXUIElement) -> Bool {
    ["AXIdentifier", kAXTitleAttribute, kAXDescriptionAttribute].contains {
        labels.contains(value(e, $0) as? String ?? "")
    }
}
func visible(_ element: AXUIElement, within bounds: CGRect) -> Bool {
    guard let rect = frame(element) else { return false }
    return bounds.insetBy(dx: 4, dy: 4).contains(CGPoint(x: rect.midX, y: rect.midY))
}
func report(_ status: String, matches: Int, visited: Int, dispatched: Bool = false, result: Int32 = 0) {
    let data = try! JSONSerialization.data(withJSONObject: [
        "status": status, "pid": pid, "operation": operation, "matches": matches, "visited": visited,
        "owned": true, "trusted": true, "dispatched": dispatched, "axResult": result
    ], options: [.sortedKeys])
    print(String(decoding: data, as: UTF8.self))
}
// Swift AXUIElement references remain typed; avoid AppleScript's stale
// 'item 1 of entire contents' specifier coercion observed in the prior hosted run.
func census() -> (matches: [AXUIElement], visited: Int)? {
    guard let windows = value(root, kAXWindowsAttribute) as? [AXUIElement], !windows.isEmpty else { return nil }
    // In 0.5.0 the update action moved into Settings > About. Use
    // exact owned main-window geometry, never a hidden retained page item.
    var pending: [(AXUIElement, Int, CGRect)] = windows.compactMap { window in
        guard own(window), let bounds = frame(window),
              bounds.width >= 800, bounds.height >= 580 else { return nil }
        return (window, 0, bounds)
    }
    guard !pending.isEmpty else { return nil }
    var seen = Set<CFHashCode>()
    var matches: [AXUIElement] = []
    while let (e, depth, bounds) = pending.popLast() {
        guard own(e), depth <= 24, seen.count < 3000 else { return nil }
        guard seen.insert(CFHash(e)).inserted else { continue }
        if value(e, "AXHidden") as? Bool == true { continue }
        let role = value(e, kAXRoleAttribute) as? String
        if role == kAXButtonRole,
           value(e, kAXEnabledAttribute) as? Bool == true {
            if labelsMatch(e) && visible(e, within: bounds) {
                var actions: CFArray?
                if AXUIElementCopyActionNames(e, &actions) == .success,
                   (actions as? [String])?.contains(kAXPressAction) == true {
                    matches.append(e)
                }
            }
        }
        let children = value(e, kAXChildrenAttribute) as? [AXUIElement] ?? []
        if depth == 24 && !children.isEmpty { return nil }
        pending.append(contentsOf: children.map { ($0, depth + 1, bounds) })
    }
    return (matches, seen.count)
}

for attempt in 0..<4 {
    if let found = census() {
        if operation == "observe" { report("observed", matches: found.matches.count, visited: found.visited); exit(0) }
        if found.matches.count > 1 { report("ambiguous", matches: found.matches.count, visited: found.visited); exit(68) }
        if let target = found.matches.first {
            // Revalidate ownership and current trusted foreground immediately before one action.
            guard own(target), AXIsProcessTrusted(),
                  NSWorkspace.shared.frontmostApplication?.processIdentifier == pid,
                  value(target, kAXRoleAttribute) as? String == kAXButtonRole,
                  value(target, kAXEnabledAttribute) as? Bool == true,
                  labelsMatch(target),
                  let windows = value(root, kAXWindowsAttribute) as? [AXUIElement],
                  windows.contains(where: { window in
                      guard own(window), let bounds = frame(window),
                            bounds.width >= 800, bounds.height >= 580 else { return false }
                      return visible(target, within: bounds)
                  }) else { exit(67) }
            let pressed = AXUIElementPerformAction(target, kAXPressAction as CFString)
            report(pressed == .success ? "pressed" : "press-failed", matches: 1, visited: found.visited,
                   dispatched: true, result: pressed.rawValue)
            // Never retry after dispatch: the native action may already have happened.
            exit(pressed == .success ? 0 : 69)
        }
        if attempt == 3 { report("missing", matches: 0, visited: found.visited); exit(68) }
    }
    Thread.sleep(forTimeInterval: 0.3)
}
print("AX_CENSUS_UNAVAILABLE")
exit(68)
