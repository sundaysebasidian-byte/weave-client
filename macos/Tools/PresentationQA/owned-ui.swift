import AppKit
import ApplicationServices
import CoreGraphics
import Foundation
import Darwin

guard ProcessInfo.processInfo.environment["GITHUB_ACTIONS"] == "true",
      ProcessInfo.processInfo.environment["RUNNER_ENVIRONMENT"] == "github-hosted",
      ProcessInfo.processInfo.environment["GITHUB_REPOSITORY_ID"] == "1335945585",
      CommandLine.arguments.count >= 4,
      let pid = Int32(CommandLine.arguments[1]), pid > 1 else { exit(64) }
let appPath = URL(fileURLWithPath: CommandLine.arguments[2], isDirectory: true).resolvingSymlinksInPath()
let action = CommandLine.arguments[3]
let apps = NSRunningApplication.runningApplications(withBundleIdentifier: "io.weave.client.macos")
guard apps.count == 1, let app = apps.first, app.processIdentifier == pid,
      app.bundleURL?.resolvingSymlinksInPath() == appPath else { exit(65) }
func output(_ value: [String: Any]) {
    let data = try! JSONSerialization.data(withJSONObject: value, options: .sortedKeys)
    print(String(decoding: data, as: UTF8.self))
}
if action == "quit" { let ok = app.terminate(); output(["normalQuitRequested":ok,"pid":pid]);exit(ok ? 0 : 2) }
if action == "activate" { let ok = app.activate(options: [.activateAllWindows]);output(["activated":ok,"pid":pid]);exit(ok ? 0 : 2) }
guard AXIsProcessTrusted() else { output(["trusted":false,"pid":pid]);exit(66) }
let root = AXUIElementCreateApplication(pid)
AXUIElementSetMessagingTimeout(root, 2)
func value(_ e: AXUIElement,_ key: String) -> CFTypeRef? {
    var result: CFTypeRef?
    return AXUIElementCopyAttributeValue(e, key as CFString, &result) == .success ? result : nil
}
func own(_ e: AXUIElement) -> Bool { var actual: pid_t=0;return AXUIElementGetPid(e,&actual) == .success && actual==pid }
func string(_ e: AXUIElement,_ name: String) -> String { value(e,name) as? String ?? "" }
func role(_ e: AXUIElement) -> String { string(e,kAXRoleAttribute) }
func labels(_ e: AXUIElement) -> [String] {
    [kAXTitleAttribute,kAXDescriptionAttribute,kAXValueAttribute,"AXIdentifier"].map { string(e,$0) }.filter{ !$0.isEmpty }
}
func point(_ e: AXUIElement,_ key: String) -> CGPoint? {
    guard let raw=value(e,key), CFGetTypeID(raw)==AXValueGetTypeID() else{return nil}
    let item=unsafeBitCast(raw,to:AXValue.self);var p=CGPoint.zero
    return AXValueGetValue(item,.cgPoint,&p) ? p : nil
}
func size(_ e:AXUIElement)->CGSize? {
    guard let raw=value(e,kAXSizeAttribute),CFGetTypeID(raw)==AXValueGetTypeID() else{return nil}
    let item=unsafeBitCast(raw,to:AXValue.self);var result=CGSize.zero
    return AXValueGetValue(item,.cgSize,&result) ? result : nil
}
func all(_ roots:[AXUIElement]) -> [AXUIElement] {
    var queue=roots.map{($0,0)},seen=Set<CFHashCode>(),result:[AXUIElement]=[]
    while let (e,depth)=queue.popLast() {
        guard result.count<1000 else {break}
        guard depth<20,own(e),seen.insert(CFHash(e)).inserted else{continue}
        if value(e,"AXHidden") as? Bool == true {continue}
        result.append(e)
        for k in [kAXChildrenAttribute,"AXVisibleChildren"] {
            for c in value(e,k) as? [AXUIElement] ?? [] { queue.append((c,depth+1)) }
        }
    }
    return result
}
func windows()->[AXUIElement]{(value(root,kAXWindowsAttribute) as? [AXUIElement] ?? []).filter(own)}
func cgWindows()->[[String:Any]] {
    let all=CGWindowListCopyWindowInfo([.optionAll,.excludeDesktopElements],kCGNullWindowID) as? [[String:Any]] ?? []
    return all.compactMap{ w in
        guard (w[kCGWindowOwnerPID as String] as? NSNumber)?.int32Value==pid,
              let rect=w[kCGWindowBounds as String] as? [String:Double],
              let x=rect["X"],let y=rect["Y"],let width=rect["Width"],let height=rect["Height"],
              let identifier=(w[kCGWindowNumber as String] as? NSNumber)?.intValue else{return nil}
        return ["id":identifier,"x":x,"y":y,"width":width,"height":height,
                "onscreen":(w[kCGWindowIsOnscreen as String] as? NSNumber)?.boolValue ?? false]
    }
}
func census()->[String:Any] {
    let w=cgWindows(), ax=windows()
    let main=w.filter{($0["width"] as! Double)>=800 && ($0["height"] as! Double)>=580}
    let mini=w.filter{(250.0...500.0).contains($0["width"] as! Double) && ($0["height"] as! Double)>=60}
    let allowed = ["已连接", "未连接", "正在连接", "连接失败", "正在断开", "正在打开订阅库"]
    let headline = all(ax).filter { role($0) != kAXButtonRole }.flatMap(labels).first { text in
        allowed.contains { text == $0 || text.hasPrefix($0 + " ·") }
    } ?? ""
    return ["pid":pid,"trusted":true,"headline":headline,"captureAccess":CGPreflightScreenCaptureAccess(),"axWindowCount":ax.count,"windowOwnerCount":w.count,
            "mainWindowCount":main.count,"miniWindowCount":mini.count,"cgMainMiniCount":main.count+mini.count,
            "onscreenMainCount":main.filter{($0["onscreen"] as? Bool)==true}.count,
            "onscreenMiniCount":mini.filter{($0["onscreen"] as? Bool)==true}.count,
            "main":main,"mini":mini,"reduceMotion":NSWorkspace.shared.accessibilityDisplayShouldReduceMotion]
}
if action == "state" { output(census());exit(0) }
let origins=["connection":"连接","routes":"分流","subscriptions":"订阅","transfer":"互传","diagnostics":"检测","settings":"设置"]
let titles=["routes":"分流","subscriptions":"订阅","transfer":"局域网互传","diagnostics":"检测","settings":"设置"]
func button(_ e:AXUIElement)->Bool {
    guard role(e)==kAXButtonRole else{return false}
    var names: CFArray?
    return AXUIElementCopyActionNames(e,&names) == .success && (names as? [String] ?? []).contains(kAXPressAction)
}
func pick(_ values:[AXUIElement],_ key:String,_ text:String)->[AXUIElement] {
    let exact=values.filter { button($0) && string($0,"AXIdentifier")==key }
    if !exact.isEmpty {return exact}
    return values.filter{button($0)&&labels($0).contains(text)}
}
func press(_ item:AXUIElement)->AXError {
    guard own(item),AXIsProcessTrusted() else{return .illegalArgument}
    if let enabled=value(item,kAXEnabledAttribute) as? NSNumber,!enabled.boolValue{return .failure}
    return AXUIElementPerformAction(item,kAXPressAction as CFString)
}
func millis(_ began:UInt64)->Double{Double(DispatchTime.now().uptimeNanoseconds-began)/1e6}
if action=="rail" {
    guard CommandLine.arguments.count==5,let wanted=origins[CommandLine.arguments[4]],windows().count==1,let main=windows().first,
          let origin=point(main,kAXPositionAttribute) else{exit(67)}
    let page=CommandLine.arguments[4]
    let candidates=pick(all(windows()),"weave.navigation."+page,wanted).filter { e in
        guard let p=point(e,kAXPositionAttribute) else{return false}
        return p.x>=origin.x-5 && p.x<origin.x+220
    }
    guard candidates.count==1 else { output(["railMatches":candidates.count,"page":page]);exit(68) }
    let start=DispatchTime.now().uptimeNanoseconds
    let result=press(candidates[0]);let returnMs=millis(start)
    guard result == .success else {output(["page":page,"axResult":result.rawValue,"dispatchMs":returnMs]);exit(69)}
    var semantic=false
    while millis(start)<2500 {
        let now=all(windows())
        if page=="connection" {
            semantic=now.contains { e in button(e) && (string(e,"AXIdentifier")=="weave.connection.power" ||
                labels(e).contains(where:{["连接","断开","取消连接"].contains($0)}) &&
                (point(e,kAXPositionAttribute)?.x ?? 0)>origin.x+220) }
        } else if let title=titles[page] {
            semantic=now.contains{e in role(e) != kAXButtonRole && labels(e).contains(title) &&
                (point(e,kAXPositionAttribute)?.x ?? 0)>origin.x+185}
        }
        if semantic{break}
        Thread.sleep(forTimeInterval:0.012)
    }
    output(["page":page,"dispatchMs":returnMs,"semanticMs":millis(start),"semanticObserved":semantic,"axResult":result.rawValue])
    exit(semantic ? 0 : 70)
}
if action=="settings-scroll-set" || action=="settings-scroll-read" {
    guard windows().count==1,let win=windows().first,let origin=point(win,kAXPositionAttribute) else {
        output(["available":false,"reason":"no unique main window"]);exit(0)
    }
    let scroll=all(windows()).filter { e in
        role(e)==kAXScrollAreaRole && (point(e,kAXPositionAttribute)?.x ?? 0)>origin.x+180 &&
        (size(e)?.width ?? 0)>380 && (size(e)?.height ?? 0)>220 && value(e,kAXVerticalScrollBarAttribute) != nil
    }
    guard scroll.count==1,let raw=value(scroll[0],kAXVerticalScrollBarAttribute),CFGetTypeID(raw)==AXUIElementGetTypeID() else {
        output(["available":false,"scrollMatches":scroll.count]);exit(0)
    }
    let bar=unsafeBitCast(raw,to:AXUIElement.self)
    guard own(bar) else{output(["available":false,"reason":"unowned bar"]);exit(0)}
    if action=="settings-scroll-set" {
        let result=AXUIElementSetAttributeValue(bar,kAXValueAttribute as CFString,NSNumber(value:0.56))
        guard result == .success else{output(["available":false,"axResult":result.rawValue]);exit(0)}
        Thread.sleep(forTimeInterval:0.2)
    }
    guard let position=value(bar,kAXValueAttribute) as? NSNumber else{output(["available":false]);exit(0)}
    output(["available":true,"position":position.doubleValue,"action":action]);exit(0)
}
if action=="compact" {
    let candidates=pick(all(windows()),"weave.presentation.compact","进入精简模式")
    guard candidates.count==1 else {output(["compactMatches":candidates.count]);exit(68)}
    let start=DispatchTime.now().uptimeNanoseconds;let result=press(candidates[0])
    output(["compactDispatchMs":millis(start),"axResult":result.rawValue,"singleDispatch":true])
    exit(0) // Actual closed windows/PID/flow must be verified independently.
}
if action=="close" {
    guard windows().count==1,let main=windows().first,let item=value(main,kAXCloseButtonAttribute),CFGetTypeID(item)==AXUIElementGetTypeID() else{exit(68)}
    let target=unsafeBitCast(item,to:AXUIElement.self)
    guard own(target) else{exit(68)}
    let result=press(target);output(["closeAXResult":result.rawValue,"singleDispatch":true]);exit(0)
}
if ["open-full","menu-node2","menu-reconnect","menu-connect","menu-disconnect"].contains(action) {
    guard let extra=value(root,"AXExtrasMenuBar"),CFGetTypeID(extra)==AXUIElementGetTypeID() else{output(["extrasAvailable":false]);exit(68)}
    let bar=unsafeBitCast(extra,to:AXUIElement.self)
    guard own(bar) else{exit(68)}
    let entries=all([bar]).filter{role($0)==kAXMenuBarItemRole && labels($0).contains(where:{$0=="Weave"||$0.hasPrefix("Weave ·")})}
    guard entries.count==1 else{output(["entryMatches":entries.count]);exit(68)}
    let first=press(entries[0]);guard first == .success else{output(["menuAXResult":first.rawValue]);exit(69)}
    func find(_ text:String)->[AXUIElement] {
        let start=DispatchTime.now().uptimeNanoseconds
        var candidates:[AXUIElement]=[]
        while millis(start)<2500 {
            candidates=all([bar]).filter{role($0)==kAXMenuItemRole && labels($0).contains(text)}
            if !candidates.isEmpty{break}
            Thread.sleep(forTimeInterval:0.025)
        }
        return candidates
    }
    var target="打开 Weave"
    switch action {
    case "menu-node2":
        let parents=find("选择节点")
        guard parents.count==1 else{output(["submenuMatches":parents.count]);exit(68)}
        // On some AppKit versions the child AXMenu is exposed before the
        // submenu is opened. Otherwise request only an advertised user action.
        if find("Node 2").isEmpty {
            var actions:CFArray?
            guard AXUIElementCopyActionNames(parents[0],&actions) == .success else {exit(68)}
            let names=actions as? [String] ?? []
            let selected=names.contains(kAXShowMenuAction) ? kAXShowMenuAction : kAXPressAction
            guard names.contains(selected),own(parents[0]) else{exit(68)}
            let result=AXUIElementPerformAction(parents[0],selected as CFString)
            guard result == .success else{output(["submenuAXResult":result.rawValue]);exit(69)}
        }
        target="Node 2"
    case "menu-reconnect":target="重新连接"
    case "menu-connect":target="连接"
    case "menu-disconnect":target="断开"
    default:break
    }
    let candidates=find(target)
    guard candidates.count==1 else{output(["menuMatches":candidates.count,"target":target]);exit(68)}
    let result=press(candidates[0]);output(["menuAction":action,"menuTarget":target,"axResult":result.rawValue,"singleDispatch":true])
    exit(0) // Verify the resulting real state/traffic independently.
}
exit(64)
