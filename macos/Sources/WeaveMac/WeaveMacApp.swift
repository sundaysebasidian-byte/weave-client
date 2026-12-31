import AppKit
import SwiftUI

@main
struct WeaveMacApp: App {
    @NSApplicationDelegateAdaptor(WeaveAppDelegate.self) private var appDelegate
    @StateObject private var model: AppModel

    init() {
        // Before the first view is drawn, so it starts in the chosen language and colours.
        let model = AppModel()
        Localization.current = model.preferences.language
        WeavePalette.current = model.preferences.palette
        _model = StateObject(wrappedValue: model)
    }

    var body: some Scene {
        Window("Weave", id: "main") {
            ContentView()
                .environmentObject(model)
                .environmentObject(model.vault)
                .onAppear {
                    appDelegate.model = model
                    model.preferences.apply()
                    model.startAutomaticUpdates()
                }
                .task {
                    // Long enough for the window to draw before the keychain can block it.
                    try? await Task.sleep(for: .milliseconds(300))
                    model.openLibrary()
                }
        }
        .windowStyle(.titleBar)
        .defaultSize(width: 1080, height: 720)
        .commands {
            CommandGroup(replacing: .newItem) {}
            CommandGroup(after: .appSettings) {
                Button(L("立即上锁")) { model.preferences.lock() }
                    .keyboardShortcut("l", modifiers: [.command, .control])
                    .disabled(!model.preferences.appLock)
            }
        }

        MenuBarExtra(isInserted: Binding(get: { model.preferences.menuBar },
                                         set: { model.preferences.setMenuBar($0) })) {
            MenuBarMenu(model: model)
        } label: {
            Image(systemName: model.core.state.isConnected ? "point.3.filled.connected.trianglepath.dotted"
                  : "point.3.connected.trianglepath.dotted")
                .accessibilityLabel("Weave")
        }
    }
}

private struct MenuBarMenu: View {
    @ObservedObject var model: AppModel
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        let core = model.core
        let active = core.hasOwnedSession || core.state == .starting
        Text(L(core.state.rawValue))
        if core.state.isConnected {
            LiveRates(live: core.live)
        }
        Button(L(active ? "断开" : "连接")) { model.toggleConnection() }
            .disabled(core.state == .stopping || model.preferences.locked
                      || (!active && (model.selectedSubscription == nil || model.selectionIssue != nil)))
        Divider()
        Picker(L("分流模式"), selection: Binding(get: { model.routing.mode },
                                             set: { value in model.updateRouting { $0.mode = value } })) {
            ForEach(RoutingSettings.Mode.allCases, id: \.self) { Text(L($0.title)).tag($0) }
        }
        .disabled(model.preferences.locked)
        if model.reconnectNeeded, core.state.isConnected {
            Button(L("重新连接")) { model.reconnect() }.disabled(model.preferences.locked)
        }
        Divider()
        Button(L("打开 Weave")) {
            openWindow(id: "main")
            NSApplication.shared.activate(ignoringOtherApps: true)
        }
        Button(L("退出 Weave")) { NSApplication.shared.terminate(nil) }.keyboardShortcut("q")
    }
}

private struct LiveRates: View {
    @ObservedObject var live: LiveMeter

    var body: some View {
        Text("↓ \(HomeDisplay.rate(live.reading.download))  ↑ \(HomeDisplay.rate(live.reading.upload))")
    }
}

@MainActor
final class WeaveAppDelegate: NSObject, NSApplicationDelegate {
    weak var model: AppModel?
    private var terminating = false

    func applicationDidFinishLaunching(_ notification: Notification) {
        for name in [NSWorkspace.screensDidSleepNotification, NSWorkspace.sessionDidResignActiveNotification] {
            NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(lock), name: name, object: nil)
        }
        for name in [NSMenu.didBeginTrackingNotification, NSMenu.didEndTrackingNotification] {
            NotificationCenter.default.addObserver(self, selector: #selector(menuTracking), name: name, object: nil)
        }
    }

    @objc private func menuTracking(_ notification: Notification) {
        model?.core.live.watch(.menu, notification.name == NSMenu.didBeginTrackingNotification)
    }

    func applicationDidHide(_ notification: Notification) { lock() }

    @objc private func lock() { model?.preferences.lock() }

    /// Without a menu bar item there would be no way back to a closed window.
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        model?.preferences.menuBar != true
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        guard let model else { return .terminateNow }
        guard !terminating else { return .terminateLater }
        terminating = true
        Task {
            await model.shutdown()
            sender.reply(toApplicationShouldTerminate: true)
        }
        return .terminateLater
    }
}
