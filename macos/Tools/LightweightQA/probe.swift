// Disposable hosted CI-only native observer. It never authorizes or handles a
// system authentication prompt, and never performs input on an unrelated app.
import AppKit
import ApplicationServices
import CoreGraphics
import CryptoKit
import Foundation
import Security
import Darwin

let env = ProcessInfo.processInfo.environment
guard env["GITHUB_ACTIONS"] == "true", env["RUNNER_ENVIRONMENT"] == "github-hosted",
      env["GITHUB_REPOSITORY_ID"] == "1335945585", env["GITHUB_WORKFLOW"] == "macOS integrity",
      env["GITHUB_JOB"] == "test-and-build" else { exit(64) }
let args = CommandLine.arguments
func emit(_ value: [String: Any]) {
    let data = try! JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
    print(String(decoding: data, as: UTF8.self))
    fflush(stdout)
}
if args.count == 5, args[1] == "seed" {
    // The key and encrypted library are synthetic and confined to the runner.
    let key = try Data(contentsOf: URL(fileURLWithPath: args[2]))
    guard key.count == 32 else { exit(64) }
    let mode = args[4]
    if mode == "host-scale" {
        // Only the explicitly owned offline supplemental scale fixture.
        // No external endpoints, user subscription contents, production key,
        // or changes to the ordinary/connected 150-node seed modes.
        guard env["WEAVE_MAIN_HOST_COMPARISON"] == "1",
              env["WEAVE_MAIN_HOST_SCALE_COMPARISON"] == "1",
              env["WEAVE_MAIN_HOST_CONNECTED_COMPARISON"] != "1" else { exit(64) }
        func nodeName(_ provider: Int, _ node: Int) -> String {
            "🇭🇰 " + String(format: "Scale S%02d N%04d", provider, node) +
                (provider == 5 && node.isMultiple(of: 10) ? " Retired" : "") + " x1"
        }
        func profile(_ provider: Int, _ count: Int) -> String {
            "proxies:\n" + (1...count).map { node in
                "  - {name: '\(nodeName(provider,node))', type: http, server: example.invalid, port: \(10000+provider*600+node)}"
            }.joined(separator: "\n") + "\n"
        }
        var entries: [[String: Any]] = []
        var currentBytes = 0
        var previousBytes = 0
        for provider in 1...6 {
            let payload = profile(provider, 500)
            currentBytes += payload.utf8.count
            var entry: [String: Any] = [
                "id": String(format: "20000000-0000-4000-8000-%012d", provider),
                "name": String(format: "Scale QA %02d", provider), "source": "",
                "nodeCount": 500, "updatedAt": 0, "payload": payload
            ]
            switch provider {
            case 2: entry["options"] = ["hiddenWords": ["no fixture match"]]
            case 3: entry["options"] = ["maxMultiplier": 3.0]
            case 4: entry["options"] = ["hidden": [nodeName(provider, 250)]]
            case 5: entry["options"] = ["hiddenWords": ["Retired"]]
            case 6: entry["options"] = ["hidden": ["no longer present"], "aliases": [nodeName(provider, 1): "Local alias"]]
            default: break
            }
            if provider == 2 || provider == 5 {
                let previous = profile(provider, 480)
                previousBytes += previous.utf8.count
                entry["previous"] = previous
            }
            entries.append(entry)
        }
        let plain = try JSONSerialization.data(withJSONObject: entries, options: [.sortedKeys])
        let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key))
        guard let data = box.combined else { exit(65) }
        try data.write(to: URL(fileURLWithPath: args[3]), options: .atomic)
        let fixtureSHA = SHA256.hash(data: plain).map { String(format: "%02x", $0) }.joined()
        emit(["ok": true, "providers": 6, "nodesPerProvider": 500, "sourceNodeCount": 3000,
              "expectedOfferedCounts": [500,500,500,499,450,500], "currentPayloadBytes": currentBytes,
              "previousPayloadBytes": previousBytes, "plaintextBytes": plain.count, "fixturePlainSHA256": fixtureSHA])
        exit(0)
    }
    var server = "example.invalid", port = 9
    if mode.hasPrefix("host-connected:") {
        guard env["WEAVE_MAIN_HOST_CONNECTED_COMPARISON"] == "1",
              let ownedPort = Int(mode.dropFirst("host-connected:".count)),
              (1024...65535).contains(ownedPort) else { exit(64) }
        // This optional synthetic profile only addresses its own loopback fixture.
        server = "127.0.0.1"
        port = ownedPort
    } else {
        guard ["empty", "full"].contains(mode) else { exit(64) }
    }
    let nodes = (1...150).map { "  - {name: 'Node \($0)', type: http, server: \(server), port: \(port)}" }
    let items: [[String: Any]] = mode == "empty" ? [] :
        [["id": "20000000-0000-4000-8000-000000000001", "name": "Synthetic QA",
          "source": "", "nodeCount": 150, "updatedAt": 0,
          "payload": "proxies:\n" + nodes.joined(separator: "\n") + "\n"]]
    let box = try AES.GCM.seal(JSONSerialization.data(withJSONObject: items), using: SymmetricKey(data: key))
    guard let data = box.combined else { exit(65) }
    try data.write(to: URL(fileURLWithPath: args[3]), options: .atomic)
    exit(0)
}
guard args.count == 4, let wanted = Int32(args[3]), wanted >= 0 else { exit(64) }
let action = args[1]
let path = URL(fileURLWithPath: args[2], isDirectory: true).resolvingSymlinksInPath()
func ownedApp() -> NSRunningApplication? {
    let apps = NSRunningApplication.runningApplications(withBundleIdentifier: "io.weave.client.macos")
    guard apps.count == 1, let app = apps.first, app.bundleURL?.resolvingSymlinksInPath() == path,
          wanted == 0 || wanted == app.processIdentifier else { return nil }
    return app
}
func fail(_ reason: String) -> Never { emit(["ok": false, "reason": reason]); exit(1) }
func ownedWindows(_ pid: pid_t) -> [[String: Any]]? {
    guard let list = CGWindowListCopyWindowInfo([.optionAll, .excludeDesktopElements], kCGNullWindowID)
        as? [[String: Any]] else { return nil }
    return list.compactMap { w in
        guard (w[kCGWindowOwnerPID as String] as? NSNumber)?.int32Value == pid,
              let b = w[kCGWindowBounds as String] as? [String: Double],
              let width = b["Width"], let height = b["Height"],
              let layer = (w[kCGWindowLayer as String] as? NSNumber)?.intValue else { return nil }
        return ["width": width, "height": height, "layer": layer,
                "visible": (w[kCGWindowIsOnscreen as String] as? NSNumber)?.boolValue ?? false]
    }
}
func kind(_ w: [String: Any]) -> String {
    let width = w["width"] as! Double, height = w["height"] as! Double
    if width >= 800 && height >= 580 { return "main" }
    if (250...500).contains(width) && height >= 60 { return "mini" }
    return "other"
}
func axWindows(_ root: AXUIElement) -> (AXError, [AXUIElement]) {
    var raw: CFTypeRef?
    let status = AXUIElementCopyAttributeValue(root, kAXWindowsAttribute as CFString, &raw)
    return (status, raw as? [AXUIElement] ?? [])
}
if action == "capabilities" {
    guard wanted == 0 else { fail("invalid capability scope") }
    // Query existing permission only. Never request TCC authorization,
    // change settings, access screen pixels or interact with another process.
    let ax = AXIsProcessTrusted(), cg = CGPreflightScreenCaptureAccess()
    emit(["ok": ax && cg, "axTrusted": ax, "cgAllowed": cg])
    exit(ax && cg ? 0 : 1)
}
if action == "keychain-status" {
    guard wanted == 0 else { fail("invalid capability scope") }
    // Read only the current default status, not an item or a secret. This
    // observer never unlocks or changes any keychain.
    var keychain: SecKeychain?
    let copied = SecKeychainCopyDefault(&keychain)
    guard copied == errSecSuccess, let keychain else {
        emit(["ok": false, "keychainStatus": copied]); exit(1)
    }
    var status: SecKeychainStatus = 0
    let result = SecKeychainGetStatus(keychain, &status)
    emit(["ok": result == errSecSuccess, "keychainStatus": result,
          "defaultUnlocked": status & kSecUnlockStateStatus != 0,
          "defaultReadable": status & kSecReadPermStatus != 0])
    exit(result == errSecSuccess ? 0 : 1)
}
if action == "watch-cold" || action == "watch-ordinary" {
    let cold = action == "watch-cold"
    guard wanted == 0, (!cold || AXIsProcessTrusted()), CGPreflightScreenCaptureAccess(),
          NSRunningApplication.runningApplications(withBundleIdentifier: "io.weave.client.macos").isEmpty
    else { fail("not a fresh observable cold launch") }
    print("READY"); fflush(stdout)
    let deadline = Date().addingTimeInterval(22)
    var app: NSRunningApplication?
    while Date() < deadline {
        if let owned = ownedApp() { app = owned; break }
        Thread.sleep(forTimeInterval: 0.025)
    }
    guard let app else { fail("cold app not found") }
    let pid = app.processIdentifier
    if !cold {
        // Capture an actual ordinary main window before a system-owned
        // authentication sheet could obscure it. Do not census or interact
        // with the authentication process; only the exact owned app.
        let end = Date().addingTimeInterval(18)
        var samples = 0
        while Date() < end {
            guard ownedApp()?.processIdentifier == pid, let windows = ownedWindows(pid)
            else { fail("lost exact owned app or CG census") }
            samples += 1
            let visible = windows.filter { kind($0) == "main" && ($0["visible"] as? Bool) == true }.count
            if visible > 0 && ownedApp()?.activationPolicy == .regular {
                emit(["ok": true, "pid": pid, "samples": samples, "visibleMain": visible, "dockRegular": true])
                exit(0)
            }
            Thread.sleep(forTimeInterval: 0.05)
        }
        emit(["ok": false, "pid": pid, "samples": samples, "visibleMain": 0, "dockRegular": ownedApp()?.activationPolicy == .regular])
        exit(1)
    }
    let root = AXUIElementCreateApplication(pid)
    AXUIElementSetMessagingTimeout(root, 0.4)
    let end = Date().addingTimeInterval(10)
    var samples = 0, knownAX = 0, peakAX = 0, peakMain = 0, peakMini = 0
    var regularDockSamples = 0
    while Date() < end {
        guard ownedApp()?.processIdentifier == pid, let windows = ownedWindows(pid)
        else { fail("lost exact owned app or CG census") }
        samples += 1
        if ownedApp()?.activationPolicy == .regular { regularDockSamples += 1 }
        peakMain = max(peakMain, windows.filter { kind($0) == "main" }.count)
        peakMini = max(peakMini, windows.filter { kind($0) == "mini" }.count)
        let (status, ax) = axWindows(root)
        if status == .success {
            knownAX += 1; peakAX = max(peakAX, ax.count)
        }
        Thread.sleep(forTimeInterval: 0.10)
    }
    let (finalStatus, finalAX) = axWindows(root)
    let finalAccessory = ownedApp()?.activationPolicy == .accessory
    let ok = samples >= 4 && knownAX >= 3 && finalStatus == .success &&
        finalAX.isEmpty && peakMain == 0 && peakMini == 0 && peakAX == 0 && finalAccessory
    emit(["ok": ok, "pid": pid, "samples": samples, "knownAX": knownAX,
          "peakMain": peakMain, "peakMini": peakMini, "peakAX": peakAX,
          "finalAXStatus": finalStatus.rawValue, "finalAXWindows": finalAX.count,
          "dockAccessory": finalAccessory, "regularDockSamples": regularDockSamples])
    exit(ok ? 0 : 1)
}
guard let app = ownedApp() else { fail("unique exact owned app missing") }
let pid = app.processIdentifier
if action == "pid" { emit(["ok": true, "pid": pid]); exit(0) }
if action == "quit" { let ok = app.terminate(); emit(["ok": ok, "pid": pid]); exit(ok ? 0 : 1) }
if action == "force-quit" {
    // Only the caller's verified disposable fixture process, used after failed
    // normal termination for cleanup; never counts as a graceful exit.
    guard wanted > 1 else { fail("force requires exact PID") }
    let ok = app.forceTerminate(); emit(["ok": ok, "pid": pid]); exit(ok ? 0 : 1)
}
guard AXIsProcessTrusted(), CGPreflightScreenCaptureAccess() else { fail("AX or CG observation unavailable") }
let root = AXUIElementCreateApplication(pid)
AXUIElementSetMessagingTimeout(root, 1)
func value(_ e: AXUIElement, _ key: String) -> CFTypeRef? {
    var raw: CFTypeRef?
    return AXUIElementCopyAttributeValue(e, key as CFString, &raw) == .success ? raw : nil
}
func own(_ e: AXUIElement) -> Bool {
    var actual: pid_t = 0
    return AXUIElementGetPid(e, &actual) == .success && actual == pid
}
func str(_ e: AXUIElement, _ key: String) -> String { value(e, key) as? String ?? "" }
func role(_ e: AXUIElement) -> String { str(e, kAXRoleAttribute) }
func labels(_ e: AXUIElement) -> [String] {
    [kAXTitleAttribute, kAXDescriptionAttribute, kAXValueAttribute, "AXIdentifier"].map { str(e, $0) }
}
func point(_ e: AXUIElement) -> CGPoint? {
    guard let raw = value(e, kAXPositionAttribute), CFGetTypeID(raw) == AXValueGetTypeID() else { return nil }
    var p = CGPoint.zero
    return AXValueGetValue(unsafeBitCast(raw, to: AXValue.self), .cgPoint, &p) ? p : nil
}
func size(_ e: AXUIElement) -> CGSize? {
    guard let raw = value(e, kAXSizeAttribute), CFGetTypeID(raw) == AXValueGetTypeID() else { return nil }
    var s = CGSize.zero
    return AXValueGetValue(unsafeBitCast(raw, to: AXValue.self), .cgSize, &s) ? s : nil
}
func all(_ roots: [AXUIElement]) -> [AXUIElement] {
    var queue = roots.map { ($0, 0) }, seen = Set<CFHashCode>(), result: [AXUIElement] = []
    while let (e, depth) = queue.popLast() {
        guard result.count < 650 else { break }
        guard depth < 20, own(e), seen.insert(CFHash(e)).inserted,
              value(e, "AXHidden") as? Bool != true else { continue }
        result.append(e)
        for key in [kAXChildrenAttribute, "AXVisibleChildren"] {
            for child in value(e, key) as? [AXUIElement] ?? [] { queue.append((child, depth + 1)) }
        }
    }
    return result
}
func pressable(_ e: AXUIElement) -> Bool {
    var actions: CFArray?
    return own(e) && AXUIElementCopyActionNames(e, &actions) == .success &&
        (actions as? [String] ?? []).contains(kAXPressAction)
}
func press(_ e: AXUIElement) -> AXError {
    guard own(e), pressable(e), ownedApp()?.processIdentifier == pid,
          (value(e, kAXEnabledAttribute) as? NSNumber)?.boolValue != false else { return .illegalArgument }
    return AXUIElementPerformAction(e, kAXPressAction as CFString)
}
func accepted(_ status: AXError) -> Bool { status == .success || status == .cannotComplete }
func actualWindows() -> [AXUIElement] { axWindows(root).1.filter(own) }
if action == "state" || action == "cg-state" {
    guard let windows = ownedWindows(pid) else { fail("CG census unavailable") }
    let main = windows.filter { kind($0) == "main" }, mini = windows.filter { kind($0) == "mini" }
    var report: [String: Any] = ["ok": true, "pid": pid, "axObserved": false,
          "main": main.count, "mini": mini.count,
          "dockRegular": app.activationPolicy == .regular, "dockAccessory": app.activationPolicy == .accessory,
          "visibleMain": main.filter { ($0["visible"] as? Bool) == true }.count,
          "visibleMini": mini.filter { ($0["visible"] as? Bool) == true }.count]
    if action == "state" {
        let (status, ax) = axWindows(root)
        report["ok"] = status == .success
        report["axObserved"] = status == .success
        report["axStatus"] = status.rawValue
        if status == .success { report["axWindows"] = ax.count }
        emit(report); exit(status == .success ? 0 : 1)
    }
    // CG-only for potentially blocked ordinary authentication; never fabricate AX success.
    emit(report); exit(0)
}
if action == "ready-main" {
    // The actual rail only exists after the ordinary vault opening view retires.
    let (status, ax) = axWindows(root)
    guard status == .success, let windows = ownedWindows(pid) else { fail("main readiness not observable") }
    let visibleMain = windows.filter { kind($0) == "main" && ($0["visible"] as? Bool) == true }
    let settings = all(ax).filter { e in
        own(e) && role(e) == kAXButtonRole && pressable(e) &&
            (labels(e).contains("weave.navigation.settings") || labels(e).contains("设置"))
    }
    let dockRegular = app.activationPolicy == .regular
    emit(["ok": true, "pid": pid, "readyMain": visibleMain.count == 1 && settings.count == 1 && dockRegular ? 1 : 0,
          "visibleMain": visibleMain.count, "settingsRailMatches": settings.count, "dockRegular": dockRegular])
    exit(0)
}
if action == "close-main" {
    // Same actual ordinary loaded app, use its own native close button once.
    // No hidden window discovery or global key injection.
    let candidates = actualWindows().filter { w in
        guard let extent = size(w) else { return false }
        return extent.width >= 800 && extent.height >= 580
    }
    guard candidates.count == 1, let win = candidates.first,
          let cg = ownedWindows(pid), cg.filter({ kind($0) == "main" && ($0["visible"] as? Bool) == true }).count == 1,
          let raw = value(win, kAXCloseButtonAttribute), CFGetTypeID(raw) == AXUIElementGetTypeID()
    else { fail("no unique main close button") }
    let close = unsafeBitCast(raw, to: AXUIElement.self)
    guard own(close), role(close) == kAXButtonRole, pressable(close),
          (value(close, kAXEnabledAttribute) as? NSNumber)?.boolValue != false
    else { fail("no unique main close button") }
    let status = press(close)
    emit(["ok": accepted(status), "pid": pid, "singlePress": true, "axResult": status.rawValue])
    exit(accepted(status) ? 0 : 1)
}
if action == "host-scale-ready" {
    // Read-only actual ordinary Home in the exact disposable scale fixture.
    // An enabled connect control witnesses the completed node-cache policy;
    // do not dispatch it or make a network request.
    guard env["WEAVE_MAIN_HOST_SCALE_COMPARISON"] == "1",
          env["WEAVE_MAIN_HOST_CONNECTED_COMPARISON"] != "1",
          wanted == pid, actualWindows().count == 1, let win = actualWindows().first,
          let origin = point(win), let extent = size(win),
          let cg = ownedWindows(pid),
          cg.filter({ kind($0) == "main" && ($0["visible"] as? Bool) == true }).count == 1,
          app.activationPolicy == .regular else { fail("scale Home not uniquely observable") }
    let frame = CGRect(origin: origin, size: extent)
    func visibleContent(_ e: AXUIElement) -> Bool {
        guard own(e), let p = point(e), let s = size(e), s.width > 0, s.height > 0,
              p.x > origin.x+185 else { return false }
        return frame.contains(CGPoint(x: p.x+s.width/2, y: p.y+s.height/2))
    }
    let nodes = all([win]).filter { role($0) == kAXButtonRole && visibleContent($0) && pressable($0) }
    let chooser = nodes.filter { e in
        labels(e).contains("选择节点") && labels(e).contains("Scale QA 01")
    }
    let power = nodes.filter { e in
        labels(e).contains("连接") && (value(e, kAXEnabledAttribute) as? NSNumber)?.boolValue == true
    }
    emit(["ok": true, "pid": pid, "readyScaleHome": chooser.count == 1 && power.count == 1 ? 1 : 0,
          "scaleChooserMatches": chooser.count, "enabledConnectMatches": power.count])
    exit(0)
}
if action == "host-connected-home" {
    // Read-only actual visible Home witness, scoped only to this exact process.
    guard wanted == pid, actualWindows().count == 1, let win = actualWindows().first,
          let origin = point(win), let extent = size(win), let cg = ownedWindows(pid),
          cg.filter({ kind($0) == "main" && ($0["visible"] as? Bool) == true }).count == 1
    else { fail("no unique owned host resource window") }
    let frame = CGRect(origin: origin, size: extent)
    func visibleContent(_ e: AXUIElement) -> Bool {
        guard own(e), let p = point(e), let s = size(e), s.width > 0, s.height > 0,
              p.x > origin.x+185 else { return false }
        return frame.contains(CGPoint(x: p.x+s.width/2, y: p.y+s.height/2))
    }
    let nodes = all([win])
    let headlines = nodes.filter { e in
        role(e) != kAXButtonRole && visibleContent(e) && labels(e).contains {
            $0 == "已连接" || $0.hasPrefix("已连接 ·")
        }
    }.count
    let disconnect = nodes.filter { e in
        role(e) == kAXButtonRole && visibleContent(e) && pressable(e) && labels(e).contains("断开")
    }.count
    let ok = headlines > 0 && disconnect == 1
    emit(["ok": ok, "pid":pid, "connectedHeadlineMatches":headlines, "disconnectActionMatches":disconnect])
    exit(ok ? 0 : 1)
}
if action.hasPrefix("host-rail-") {
    let page = String(action.dropFirst("host-rail-".count))
    let railTitles = ["connection":"连接", "routes":"分流", "subscriptions":"订阅", "transfer":"互传",
                      "diagnostics":"检测", "settings":"设置"]
    // All current non-Connection PageHeader titles match their exact rail title.
    // Do not keep a second stale lookup table: 0.5.3 Transfer is "互传".
    guard wanted == pid, let title = railTitles[page], actualWindows().count == 1,
          let win = actualWindows().first, let origin = point(win), let extent = size(win),
          let cg = ownedWindows(pid),
          cg.filter({ kind($0) == "main" && ($0["visible"] as? Bool) == true }).count == 1
    else { fail("no unique owned host resource window") }
    let frame = CGRect(origin: origin, size: extent)
    func visible(_ e: AXUIElement) -> Bool {
        guard own(e), let p = point(e), let s = size(e), s.width > 0, s.height > 0 else { return false }
        return frame.contains(CGPoint(x: p.x+s.width/2, y: p.y+s.height/2))
    }
    let matches = all([win]).filter { e in
        role(e) == kAXButtonRole && pressable(e) && visible(e) &&
            (point(e)?.x ?? .infinity) < origin.x+220 &&
            (labels(e).contains("weave.navigation."+page) || labels(e).contains(title))
    }
    guard matches.count == 1 else { fail("host rail not unique/visible") }
    let started = DispatchTime.now().uptimeNanoseconds
    let status = press(matches[0])
    let dispatchMs = Double(DispatchTime.now().uptimeNanoseconds-started)/1e6
    guard accepted(status) else { fail("host rail action refused") }
    let limit = started + 2_500_000_000
    var observed = false
    var semanticMatches = 0
    while DispatchTime.now().uptimeNanoseconds < limit {
        guard ownedApp()?.processIdentifier == pid else { fail("lost exact owned host resource app") }
        let nodes = all(actualWindows())
        if page == "connection" {
            semanticMatches = nodes.filter { e in
                role(e) == kAXButtonRole && visible(e) &&
                    (point(e)?.x ?? 0) > origin.x+220 &&
                    (labels(e).contains("weave.connection.power") ||
                     labels(e).contains(where: { ["连接","断开","取消连接"].contains($0) }))
            }.count
        } else {
            semanticMatches = nodes.filter { e in
                role(e) != kAXButtonRole && visible(e) && (point(e)?.x ?? 0) > origin.x+185 &&
                    labels(e).contains(title)
            }.count
        }
        observed = semanticMatches > 0
        if observed { break }
        Thread.sleep(forTimeInterval: 0.012)
    }
    emit(["ok": observed, "pid": pid, "page": page, "singlePress": true, "axResult": status.rawValue,
          "dispatchMs": dispatchMs, "semanticObserved": observed, "semanticMatches": semanticMatches,
          "semanticMs": Double(DispatchTime.now().uptimeNanoseconds-started)/1e6])
    exit(observed ? 0 : 1)
}
if action == "settings" || action == "enable" {
    guard actualWindows().count == 1, let win = actualWindows().first,
          let origin = point(win), let extent = size(win) else { fail("no unique main window") }
    let frame = CGRect(origin: origin, size: extent).insetBy(dx: 6, dy: 12)
    func visible(_ e: AXUIElement) -> Bool {
        guard let p = point(e), let s = size(e), s.width > 0, s.height > 0 else { return false }
        return frame.contains(CGPoint(x: p.x+s.width/2, y: p.y+s.height/2))
    }
    if action == "settings" {
        let matches = all([win]).filter { e in
            pressable(e) && role(e) == kAXButtonRole && visible(e) &&
                (labels(e).contains("weave.navigation.settings") || labels(e).contains("设置")) &&
                (point(e)?.x ?? .infinity) < origin.x+220
        }
        guard matches.count == 1 else { fail("settings rail not unique/visible") }
        let status = press(matches[0])
        emit(["ok": accepted(status), "pid": pid, "singlePress": true, "axResult": status.rawValue])
        exit(accepted(status) ? 0 : 1)
    }
    func options() -> [AXUIElement] {
        all([win]).filter { e in
            ["AXCheckBox", "AXSwitch", "AXButton"].contains(role(e)) && pressable(e) && visible(e) &&
            (labels(e).contains("weave.settings.lightweight-startup") ||
             labels(e).contains("下次启动使用精简模式"))
        }
    }
    var matches = options()
    if matches.isEmpty {
        let areas = all([win]).filter { e in
            role(e) == kAXScrollAreaRole && (point(e)?.x ?? 0) > origin.x+180 &&
                (size(e)?.width ?? 0) > 380 && value(e,kAXVerticalScrollBarAttribute) != nil
        }
        guard areas.count == 1, let raw = value(areas[0], kAXVerticalScrollBarAttribute),
              CFGetTypeID(raw) == AXUIElementGetTypeID() else { fail("settings scroll not unique") }
        let bar = unsafeBitCast(raw, to: AXUIElement.self)
        guard own(bar) else { fail("unowned scroll") }
        for y in [0.0, 0.2, 0.4, 0.6, 0.8, 1.0] {
            guard AXUIElementSetAttributeValue(bar,kAXValueAttribute as CFString,NSNumber(value:y)) == .success
            else { fail("settings scroll refused") }
            Thread.sleep(forTimeInterval: 0.15)
            matches = options()
            if !matches.isEmpty { break }
        }
    }
    guard matches.count == 1 else { fail("lightweight setting not unique/visible") }
    let status = press(matches[0])
    emit(["ok": accepted(status), "pid": pid, "singlePress": true, "axResult": status.rawValue])
    exit(accepted(status) ? 0 : 1)
}
if action == "menu-open-main" || action == "menu-open-mini" {
    guard let raw = value(root,"AXExtrasMenuBar"), CFGetTypeID(raw) == AXUIElementGetTypeID()
        else { fail("no status scope") }
    let bar = unsafeBitCast(raw,to:AXUIElement.self)
    guard own(bar) else { fail("unowned status scope") }
    let entries = all([bar]).filter { role($0) == kAXMenuBarItemRole && labels($0).contains {
        $0 == "Weave" || $0.hasPrefix("Weave ·")
    } && pressable($0) }
    guard entries.count == 1 else { fail("status item not unique") }
    let title = action == "menu-open-main" ? "打开 Weave" : "迷你窗口"
    // The same native accessibility element may be reachable through both
    // AXChildren and AXVisibleChildren or more than one menu container. Count
    // native identities, not occurrences; two different actionable matches
    // are still an ambiguous failure. Never act on a hidden/unowned element.
    func unique(_ nodes: [AXUIElement]) -> [AXUIElement] {
        var result: [AXUIElement] = []
        for e in nodes where own(e) {
            if !result.contains(where: { CFEqual($0, e) }) { result.append(e) }
        }
        return result
    }
    func menuCensus() -> (menus: Int, visible: [AXUIElement], matches: [AXUIElement]) {
        let menus = unique(all([bar]).filter { role($0) == kAXMenuRole })
        let visible = unique(menus.flatMap { value($0,"AXVisibleChildren") as? [AXUIElement] ?? [] }).filter {
            role($0) == kAXMenuItemRole && own($0) &&
                (size($0)?.height ?? 0) > 0 && (size($0)?.width ?? 0) > 0
        }
        let matches = visible.filter { labels($0).contains(title) && pressable($0) }
        return (menus.count, visible, matches)
    }
    let prior = menuCensus()
    guard prior.matches.isEmpty else { fail("preexisting open menu") }
    let open = press(entries[0])
    guard accepted(open) else { fail("status open refused") }
    let until = Date().addingTimeInterval(4)
    var census = menuCensus()
    while census.matches.isEmpty && Date() < until {
        Thread.sleep(forTimeInterval:0.08); census = menuCensus()
    }
    let items = census.matches
    guard items.count == 1 else {
        emit(["ok": false, "reason": "visible exact menu action not unique",
              "menuOpen": open.rawValue, "visibleMenuCount": census.menus,
              "visibleItemCount": census.visible.count, "visibleMatches": items.count])
        exit(1)
    }
    let result = press(items[0])
    emit(["ok": accepted(result), "pid": pid, "menuOpen": open.rawValue, "actionResult": result.rawValue,
          "visibleMatches": items.count, "visibleMenuCount": census.menus,
          "visibleItemCount": census.visible.count, "singlePress": true])
    exit(accepted(result) ? 0 : 1)
}
fail("unknown action")
