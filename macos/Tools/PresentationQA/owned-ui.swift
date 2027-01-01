import AppKit
import ApplicationServices
import CoreGraphics
import Foundation
import Darwin

guard ProcessInfo.processInfo.environment["GITHUB_ACTIONS"] == "true",
      ProcessInfo.processInfo.environment["RUNNER_ENVIRONMENT"] == "github-hosted",
      ProcessInfo.processInfo.environment["GITHUB_REPOSITORY_ID"] == "1335945585",
      ProcessInfo.processInfo.environment["GITHUB_REF"] == "refs/heads/qa/macos-044-incremental-native-0101",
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
    var ownOrdinaryMenuBarItems=0
    if let raw=value(root,kAXMenuBarAttribute),CFGetTypeID(raw)==AXUIElementGetTypeID() {
        let bar=unsafeBitCast(raw,to:AXUIElement.self)
        if own(bar) { ownOrdinaryMenuBarItems=all([bar]).filter{role($0)==kAXMenuBarItemRole && own($0)}.count }
    }
    return ["pid":pid,"trusted":true,"headline":headline,"captureAccess":CGPreflightScreenCaptureAccess(),"axWindowCount":ax.count,"windowOwnerCount":w.count,
            "ownOrdinaryMenuBarItems":ownOrdinaryMenuBarItems,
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
    let initial=all(windows())
    func pageVisible(_ elements:[AXUIElement])->Bool {
        if page=="connection" {
            return elements.contains { e in button(e) && (string(e,"AXIdentifier")=="weave.connection.power" ||
                labels(e).contains(where:{["连接","断开","取消连接"].contains($0)}) &&
                (point(e,kAXPositionAttribute)?.x ?? 0)>origin.x+220) }
        }
        guard let title=titles[page] else { return false }
        return elements.contains{e in role(e) != kAXButtonRole && labels(e).contains(title) &&
            (point(e,kAXPositionAttribute)?.x ?? 0)>origin.x+185}
    }
    guard !pageVisible(initial) else{output(["page":page,"beforeTargetVisible":true,"singleDispatch":false]);exit(68)}
    let candidates=pick(initial,"weave.navigation."+page,wanted).filter { e in
        guard let p=point(e,kAXPositionAttribute) else{return false}
        return p.x>=origin.x-5 && p.x<origin.x+220
    }
    guard candidates.count==1 else { output(["railMatches":candidates.count,"page":page]);exit(68) }
    let start=DispatchTime.now().uptimeNanoseconds
    let result=press(candidates[0]);let returnMs=millis(start)
    // A real previous hosted AX call returned exit 69 after one requested
    // click. Observe the independent new page only for success or the
    // documented cannotComplete result; never send a second click.
    let canObserve=result == .success || result == .cannotComplete
    var semantic=false
    if canObserve {
        while millis(start)<6000 {
            if pageVisible(all(windows())) { semantic=millis(start)<=6000; break }
            Thread.sleep(forTimeInterval:0.025)
        }
    }
    output(["page":page,"dispatchMs":returnMs,"semanticMs":millis(start),"semanticObserved":semantic,
            "axResult":result.rawValue,"singleDispatch":true,"beforeTargetVisible":false])
    exit(canObserve && semantic ? 0 : canObserve ? 70 : 69)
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
if action=="palette" {
    let choices=["sunrise":"日出·印象","twilight":"暮色花园","system":"跟随系统外观"]
    guard CommandLine.arguments.count==5,let text=choices[CommandLine.arguments[4]],
          windows().count==1,let win=windows().first,let origin=point(win,kAXPositionAttribute),
          let extent=size(win) else{exit(68)}
    let name=CommandLine.arguments[4],frame=CGRect(origin:origin,size:extent).insetBy(dx:8,dy:16)
    func matching()->[AXUIElement] { pick(all(windows()),"weave.palette."+name,text) }
    func visibleButton(_ matches:[AXUIElement])->AXUIElement? {
        guard matches.count==1,let p=point(matches[0],kAXPositionAttribute),let sz=size(matches[0]),sz.width>0,sz.height>0,
              frame.contains(CGPoint(x:p.x+sz.width/2,y:p.y+sz.height/2)) else{return nil}
        return matches[0]
    }
    var candidates=matching(),steps:[Double]=[]
    if visibleButton(candidates)==nil {
        let areas=all(windows()).filter { e in
            role(e)==kAXScrollAreaRole && (point(e,kAXPositionAttribute)?.x ?? 0)>origin.x+180 &&
            (size(e)?.width ?? 0)>380 && (size(e)?.height ?? 0)>220 && value(e,kAXVerticalScrollBarAttribute) != nil
        }
        guard areas.count==1,let raw=value(areas[0],kAXVerticalScrollBarAttribute),
              CFGetTypeID(raw)==AXUIElementGetTypeID() else{output(["palette":name,"scrollMatches":areas.count]);exit(68)}
        let bar=unsafeBitCast(raw,to:AXUIElement.self);guard own(bar) else{exit(68)}
        for position in [0.0,0.20,0.40,0.60,0.80,1.0] {
            guard AXUIElementSetAttributeValue(bar,kAXValueAttribute as CFString,NSNumber(value:position)) == .success else{exit(69)}
            steps.append(position);Thread.sleep(forTimeInterval:0.20);candidates=matching()
            if visibleButton(candidates) != nil { break }
        }
    }
    guard let button=visibleButton(candidates) else{output(["palette":name,"matches":candidates.count,"steps":steps]);exit(68)}
    let began=DispatchTime.now().uptimeNanoseconds;let result=press(button)
    output(["palette":name,"axResult":result.rawValue,"dispatchMs":millis(began),"singleDispatch":true,
            "targetWasVisible":true,"scrollSteps":steps])
    exit(result == .success || result == .cannotComplete ? 0 : 69)
}
if action=="compact" {
    guard windows().count==1,let win=windows().first,
          let origin=point(win,kAXPositionAttribute),let extent=size(win) else{exit(68)}
    let frame=CGRect(origin:origin,size:extent).insetBy(dx:8,dy:16)
    func matching()->[AXUIElement] {
        pick(all(windows()),"weave.presentation.compact","进入精简模式")
    }
    func visibleButton(_ matches:[AXUIElement])->AXUIElement? {
        guard matches.count==1,let p=point(matches[0],kAXPositionAttribute),
              let sz=size(matches[0]),sz.width>0,sz.height>0,
              frame.contains(CGPoint(x:p.x+sz.width/2,y:p.y+sz.height/2)) else{return nil}
        return matches[0]
    }
    var candidates=matching(), scrollSteps:[Double]=[]
    if visibleButton(candidates)==nil {
        // Scroll only the unique task-owned settings viewport using its
        // advertised AX scrollbar. Do not press an offscreen guessed control.
        let scroll=all(windows()).filter { e in
            role(e)==kAXScrollAreaRole && (point(e,kAXPositionAttribute)?.x ?? 0)>origin.x+180 &&
            (size(e)?.width ?? 0)>380 && (size(e)?.height ?? 0)>220 && value(e,kAXVerticalScrollBarAttribute) != nil
        }
        guard scroll.count==1,let raw=value(scroll[0],kAXVerticalScrollBarAttribute),CFGetTypeID(raw)==AXUIElementGetTypeID() else{
            output(["compactMatches":candidates.count,"scrollMatches":scroll.count]);exit(68)
        }
        let bar=unsafeBitCast(raw,to:AXUIElement.self)
        guard own(bar) else{exit(68)}
        for position in [0.0,0.2,0.4,0.6,0.8,1.0] {
            let scrolled=AXUIElementSetAttributeValue(bar,kAXValueAttribute as CFString,NSNumber(value:position))
            guard scrolled == .success else{output(["compactScrollAXResult":scrolled.rawValue]);exit(69)}
            scrollSteps.append(position)
            Thread.sleep(forTimeInterval:0.18)
            candidates=matching()
            if visibleButton(candidates) != nil { break }
        }
    }
    guard let button=visibleButton(candidates) else {
        output(["compactMatches":candidates.count,"compactVisible":false,"scrollSteps":scrollSteps]);exit(68)
    }
    let start=DispatchTime.now().uptimeNanoseconds;let result=press(button)
    output(["compactDispatchMs":millis(start),"axResult":result.rawValue,"singleDispatch":true,
            "compactVisibleBefore":true,"scrollSteps":scrollSteps])
    exit(result == .success || result == .cannotComplete ? 0 : 69) // Actual closed windows/PID/flow must be verified independently.
}
if action=="close" {
    guard windows().count==1,let main=windows().first,let item=value(main,kAXCloseButtonAttribute),CFGetTypeID(item)==AXUIElementGetTypeID() else{exit(68)}
    let target=unsafeBitCast(item,to:AXUIElement.self)
    guard own(target) else{exit(68)}
    let result=press(target);output(["closeAXResult":result.rawValue,"singleDispatch":true]);exit(result == .success || result == .cannotComplete ? 0 : 69)
}
if ["menu-open-only","menu-quit"].contains(action) {
    guard let extra=value(root,"AXExtrasMenuBar"),CFGetTypeID(extra)==AXUIElementGetTypeID() else{output(["extrasAvailable":false]);exit(68)}
    let bar=unsafeBitCast(extra,to:AXUIElement.self)
    guard own(bar) else{exit(68)}
    let entries=all([bar]).filter{role($0)==kAXMenuBarItemRole && labels($0).contains(where:{$0=="Weave"||$0.hasPrefix("Weave ·")})}
    guard entries.count==1 else{output(["entryMatches":entries.count]);exit(68)}
    let entry=entries[0]
    // R6 actual proved our presumed direct AXMenu child/AXParent was not
    // exposed. This diagnostic observes only this app's real status-bar
    // accessibility scope; it does not infer a parent or choose a duplicate.
    func visibleQuit()->[AXUIElement] {
        let values=all([bar])
        let menus=values.filter{role($0)==kAXMenuRole && own($0)}
        let visible=menus.flatMap { value($0,"AXVisibleChildren") as? [AXUIElement] ?? [] }.filter(own)
        return values.filter { e in
            guard role(e)==kAXMenuItemRole,own(e),labels(e).contains("退出 Weave"),
                  let p=point(e,kAXPositionAttribute),let sz=size(e),
                  p.x.isFinite,p.y.isFinite,sz.width>0,sz.height>0,
                  visible.contains(where:{CFEqual($0,e)}) else{return false}
            var actions:CFArray?
            return AXUIElementCopyActionNames(e,&actions) == .success && (actions as? [String] ?? []).contains(kAXPressAction)
        }
    }
    let before=visibleQuit()
    var first:AXError = .success
    var dispatched=false
    // For the ordinary external-quit regression, the observed menu has
    // to change from not-visible to actually visible after one native press.
    if action=="menu-open-only" && !before.isEmpty {
        output(["preexistingVisibleQuit":before.count,"menuTrackingProven":false]);exit(68)
    }
    if before.isEmpty {
        first=press(entry);dispatched=true
        guard first == .success || first == .cannotComplete else{output(["entryAXResult":first.rawValue]);exit(69)}
    }
    let began=DispatchTime.now().uptimeNanoseconds
    var items:[AXUIElement]=[]
    while millis(began)<2500 {
        items=visibleQuit()
        if !items.isEmpty {break}
        Thread.sleep(forTimeInterval:0.025)
    }
    guard items.count==1 else {
        let scoped = all([bar])
        output(["ownedRootMenuVisible":false,"visibleQuitMatches":items.count,
                "observedMenuRoles":scoped.filter{role($0)==kAXMenuRole}.count,
                "allExactQuitLabels":scoped.filter{role($0)==kAXMenuItemRole && labels($0).contains("退出 Weave")}.count,
                "entryDispatched":dispatched,"entryAXResult":first.rawValue]);exit(68)
    }
    if action=="menu-open-only" {
        output(["ownedRootMenuVisible":true,"beforeVisibleQuit":before.count,"afterVisibleQuit":items.count,
                "entryDispatched":dispatched,"entryAXResult":first.rawValue,"pid":pid]);exit(0)
    }
    // Quit, not Open Weave or a node, is the only supported fallback and has
    // exactly one verified visible action in this app's status scope.
    let result=press(items[0])
    output(["menuAction":"menu-quit","menuTarget":"退出 Weave","axResult":result.rawValue,
            "singleDispatch":true,"entryDispatched":dispatched,"visibleQuitMatches":items.count])
    exit(result == .success || result == .cannotComplete ? 0 : 69)
}

exit(64)
