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
case "settings": labels = ["设置", "Settings"]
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
    var pending = Array(windows.map { ($0, 0) })
    var seen = Set<CFHashCode>()
    var matches: [AXUIElement] = []
    while let (e, depth) = pending.popLast() {
        guard own(e), depth <= 24, seen.count < 3000 else { return nil }
        guard seen.insert(CFHash(e)).inserted else { continue }
        if value(e, "AXHidden") as? Bool == true { continue }
        let role = value(e, kAXRoleAttribute) as? String
        if role == kAXButtonRole,
           value(e, kAXEnabledAttribute) as? Bool == true {
            let title = value(e, kAXTitleAttribute) as? String ?? ""
            let description = value(e, kAXDescriptionAttribute) as? String ?? ""
            if labels.contains(title) || labels.contains(description) {
                var actions: CFArray?
                if AXUIElementCopyActionNames(e, &actions) == .success,
                   (actions as? [String])?.contains(kAXPressAction) == true {
                    matches.append(e)
                }
            }
        }
        let children = value(e, kAXChildrenAttribute) as? [AXUIElement] ?? []
        if depth == 24 && !children.isEmpty { return nil }
        pending.append(contentsOf: children.map { ($0, depth + 1) })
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
                  labels.contains(value(target, kAXTitleAttribute) as? String ?? "") ||
                    labels.contains(value(target, kAXDescriptionAttribute) as? String ?? "") else { exit(67) }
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
