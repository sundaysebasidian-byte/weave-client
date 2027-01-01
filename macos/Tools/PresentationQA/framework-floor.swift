import AppKit
import CoreGraphics
import Foundation
import Darwin
#if LINKED_PRESENTATION
import SwiftUI
import Vision
import CoreImage
import Charts
#endif

// An isolated architectural measurement, not the Weave app, core, or sign path.
// Store no data, create no network/service, and own only this process's controls.
@MainActor
final class FloorDelegate: NSObject, NSApplicationDelegate {
    private let mode: String
    private var status: NSStatusItem?
    private var main: NSWindow?
    init(mode: String) { self.mode=mode }
    private func emit(_ stage: String) {
        let pid=ProcessInfo.processInfo.processIdentifier
        let visible = NSApp.windows.filter { $0.isVisible }.count
        let all = CGWindowListCopyWindowInfo([.optionAll,.excludeDesktopElements],kCGNullWindowID) as? [[String:Any]] ?? []
        let sized = all.filter {
            guard ($0[kCGWindowOwnerPID as String] as? NSNumber)?.int32Value == pid,
                  let b=$0[kCGWindowBounds as String] as? [String:Double] else{return false}
            return (b["Width"] ?? 0)>=650 && (b["Height"] ?? 0)>=400
        }.count
        let row:[String:Any] = ["stage":stage,"mode":mode,"pid":pid,"appVisibleWindowCount":visible,
                                "ownedLargeCGWindows":sized,"mainObjectRetained":main != nil]
        let bytes=try! JSONSerialization.data(withJSONObject: row,options:[.sortedKeys])
        FileHandle.standardOutput.write(bytes+Data([10]))
    }
    func applicationDidFinishLaunching(_ notification: Notification) {
        let item=NSStatusBar.system.statusItem(withLength:NSStatusItem.variableLength)
        item.button?.title="Resource fixture"
        let menu=NSMenu(title:"Resource fixture")
        let row=NSMenuItem(title:"Resource fixture",action:nil,keyEquivalent:"")
        menu.addItem(row);item.menu=menu;status=item
        Task { @MainActor in
            if mode=="linked-warm" {
                #if LINKED_PRESENTATION
                NSApp.setActivationPolicy(.regular)
                let content=VStack(alignment:.leading,spacing:18) {
                    Text("Native presentation fixture").font(.title)
                    ForEach(0..<48) { index in
                        HStack { Image(systemName:"circle"); Text("Control \(index)"); Spacer(); Text("Ready") }
                    }
                }.padding(24)
                let controller=NSHostingController(rootView:ScrollView{content})
                let window=NSWindow(contentViewController:controller)
                window.styleMask=[.titled,.closable];window.isReleasedWhenClosed=false
                window.setContentSize(NSSize(width:720,height:480));main=window
                window.makeKeyAndOrderFront(nil)
                try? await Task.sleep(for:.seconds(3))
                emit("warm-visible")
                window.orderOut(nil)
                window.contentViewController=nil;window.contentView=nil;window.close()
                main=nil
                NSApp.setActivationPolicy(.accessory)
                _ = malloc_zone_pressure_relief(nil,0)
                #else
                exit(64)
                #endif
            }
            try? await Task.sleep(for:.seconds(2))
            emit("sample-ready")
            try? await Task.sleep(for:.seconds(20))
            emit("retired-sample")
            if let status { NSStatusBar.system.removeStatusItem(status) }
            status=nil
            NSApp.terminate(nil)
        }
    }
}

@main @MainActor
enum FrameworkFloor {
    static func main() {
        let env=ProcessInfo.processInfo.environment
        guard env["GITHUB_ACTIONS"]=="true",env["RUNNER_ENVIRONMENT"]=="github-hosted",
              env["GITHUB_REPOSITORY_ID"]=="1335945585",
              env["GITHUB_REF"]=="refs/heads/qa/macos-044-next-architecture-0101",
              CommandLine.arguments.count==2 else { exit(64) }
        let mode=CommandLine.arguments[1]
        #if LINKED_PRESENTATION
        guard ["linked-cold","linked-warm"].contains(mode) else{exit(64)}
        #else
        guard mode=="appkit-cold" else{exit(64)}
        #endif
        let app=NSApplication.shared
        app.setActivationPolicy(.accessory)
        let delegate=FloorDelegate(mode:mode)
        app.delegate=delegate;app.run()
        withExtendedLifetime(delegate){}
    }
}
