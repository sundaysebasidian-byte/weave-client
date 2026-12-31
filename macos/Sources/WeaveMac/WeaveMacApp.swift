import AppKit
import SwiftUI

@main
struct WeaveMacApp: App {
    @NSApplicationDelegateAdaptor(WeaveAppDelegate.self) private var appDelegate
    @StateObject private var model: AppModel
    @Environment(\.openWindow) private var openWindow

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
                    let firstLaunch = !model.launched
                    model.openLibrary()
                    guard firstLaunch, !Task.isCancelled, model.preferences.canStartInMenu,
                          model.vault.isLoaded, !model.vault.isReadOnly, !model.subscriptions.isEmpty,
                          let window = WindowPresence.shared.mainWindow, window.attachedSheet == nil,
                          !window.styleMask.contains(.fullScreen) else { return }
                    window.performClose(nil)
                }
        }
        .windowStyle(.titleBar)
        .defaultSize(width: 1080, height: 720)
        .commands {
            CommandGroup(replacing: .newItem) {}
            CommandGroup(after: .appInfo) {
                UpdateAction(model: model)
            }
            CommandGroup(after: .appSettings) {
                Button(L("迷你窗口")) { openWindow(id: "mini") }
                    .keyboardShortcut("m", modifiers: [.command, .shift])
                Button(L("立即上锁")) { model.preferences.lock() }
                    .keyboardShortcut("l", modifiers: [.command, .control])
                    .disabled(!model.preferences.appLock)
            }
        }

        Window("Weave · " + L("迷你窗口"), id: "mini") {
            MiniStatus(model: model)
                .environment(\.layoutDirection, model.preferences.language == .ar ? .rightToLeft : .leftToRight)
        }
        .windowResizability(.contentSize)

        MenuBarExtra(isInserted: Binding(get: { model.preferences.menuBar },
                                         set: { model.preferences.setMenuBar($0) })) {
            MenuBarMenu(model: model)
        } label: {
            Image(systemName: model.core.state.isConnected ? "point.3.filled.connected.trianglepath.dotted"
                  : "point.3.connected.trianglepath.dotted")
                .accessibilityLabel(model.preferences.locked ? "Weave" : "Weave · " + L(model.core.state.rawValue))
        }
    }
}

private struct MenuBarMenu: View {
    @ObservedObject var model: AppModel
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        let core = model.core
        Text("Weave · " + L(model.preferences.locked ? "Weave 已上锁" : model.compactState.rawValue))
        if !model.preferences.locked {
            if core.state.isConnected {
                LiveRates(live: core.live)
                if !model.reconnectNeeded { Text(model.compactExit) }
            }
            CompactPower(model: model)
            if core.state.isConnected {
                Button(L("重新检测延迟")) { core.measureLatency() }
                Button(L("重新连接")) { model.reconnect() }.disabled(model.nodeCacheLoading || model.selectionIssue != nil)
                Menu(L("定时断开")) {
                    if let date = model.disconnectAt { Text(date, style: .time) }
                    Button(L("不定时")) { model.scheduleDisconnect(minutes: 0) }
                    Button(L("30 分钟后")) { model.scheduleDisconnect(minutes: 30) }
                    Button(L("1 小时后")) { model.scheduleDisconnect(minutes: 60) }
                    Button(L("2 小时后")) { model.scheduleDisconnect(minutes: 120) }
                    Button(L("4 小时后")) { model.scheduleDisconnect(minutes: 240) }
                }
            }
            Divider()
            Picker(L("分流模式"), selection: Binding(get: { model.routing.mode },
                                                 set: { value in model.updateRouting { $0.mode = value } })) {
                ForEach(RoutingSettings.Mode.allCases, id: \.self) { Text(L($0.title)).tag($0) }
            }
            if model.reconnectNeeded, core.state.isConnected { Text(L("设置已改动，重新连接后生效")) }
            Divider()
            UpdateAction(model: model)
            Button(L("迷你窗口")) {
                openWindow(id: "mini")
                NSApp.activate(ignoringOtherApps: true)
            }
        }
        Button(L("打开 Weave")) {
            openWindow(id: "main")
            NSApplication.shared.activate(ignoringOtherApps: true)
        }
        Button(L("退出 Weave")) { NSApplication.shared.terminate(nil) }.keyboardShortcut("q")
    }
}

private struct UpdateAction: View {
    @ObservedObject var model: AppModel

    var body: some View {
        Group {
            switch model.updater.state {
            case .ready(let version):
                Button(L("重启并安装") + " " + version) { model.updater.installAndRestart() }
            case .available:
                Button(L("打开下载页")) { model.updater.openReleasePage() }
            case .downloading(let version):
                Text(L("正在下载 %@", version))
            case .checking:
                Text(L("正在检查"))
            default:
                if case .upToDate = model.updater.state { Text(L("已是最新版本")) }
                if case let .failed(reason) = model.updater.state { Text(reason).lineLimit(2) }
                Button(L("检查更新")) { Task { await model.updater.check() } }
            }
        }
        .disabled(model.preferences.locked)
    }
}

private extension AppModel {
    var compactState: MacConnectionState { preparingConnection ? .starting : core.state }
    var compactExit: String {
        if let id = routing.mainGroup, let group = routing.groups.first(where: { $0.id == id }) { return group.name }
        guard let node = selectedNodeName else { return L("自动选择") }
        return selectedSubscription?.settings.aliases[node] ?? ClashNodeNames.display(node)
    }
}

private struct CompactPower: View {
    @ObservedObject var model: AppModel

    var body: some View {
        let state = model.compactState
        let active = model.core.hasOwnedSession || state == .starting
        Button(L(state == .starting ? "取消连接" : active ? "断开" : "连接")) { model.toggleConnection() }
            .disabled(state == .stopping || model.preferences.locked || !model.vault.isLoaded ||
                      (!active && (!model.core.coreAvailable || model.nodeCacheLoading ||
                                   model.selectedSubscription == nil || model.selectionIssue != nil)))
    }
}

/// Same session and trust boundary as the main window. This is an in-app
/// floating utility window, with no shared container or extension entitlement.
struct MiniStatus: View {
    @ObservedObject var model: AppModel
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if model.preferences.locked {
                Label(L("Weave 已上锁"), systemImage: "lock")
            } else {
                HStack {
                    Text(L(model.compactState.rawValue)).font(.headline)
                    Spacer()
                    CompactPower(model: model).buttonStyle(.borderedProminent)
                }
                if model.core.state.isConnected {
                    Text(model.reconnectNeeded ? L("设置已改动，重新连接后生效") : model.compactExit)
                        .lineLimit(2).truncationMode(.middle)
                    LiveRates(live: model.core.live).monospacedDigit()
                        .background(MiniVisibility(live: model.core.live))
                    if model.reconnectNeeded {
                        Button(L("重新连接")) { model.reconnect() }
                            .disabled(model.nodeCacheLoading || model.selectionIssue != nil)
                    }
                } else if let issue = model.selectionIssue {
                    Text(L(issue)).lineLimit(3)
                } else if model.core.state == .failed {
                    Text(L(model.core.message)).lineLimit(3)
                }
                if model.core.blocking && !model.core.state.isConnected {
                    Text(L("断网保护生效中：除本地网络外已暂停联网"))
                }
            }
            HStack {
                Button(L("打开 Weave")) {
                    openWindow(id: "main")
                    NSApp.activate(ignoringOtherApps: true)
                }
                Spacer()
                if !model.preferences.locked, case .ready = model.updater.state { UpdateAction(model: model) }
            }
        }
        .padding(16)
        .frame(width: 328, alignment: .leading)
        .background(FloatingWindow())
    }

    private struct FloatingWindow: NSViewRepresentable {
        final class Probe: NSView {
            override func viewDidMoveToWindow() {
                super.viewDidMoveToWindow()
                window?.level = .floating
            }
        }
        func makeNSView(context: Context) -> Probe { Probe() }
        func updateNSView(_ view: Probe, context: Context) {}
    }

    private struct MiniVisibility: NSViewRepresentable {
        let live: LiveMeter
        final class Probe: NSView {
            weak var live: LiveMeter?
            override func viewDidMoveToWindow() {
                super.viewDidMoveToWindow()
                let center = NotificationCenter.default
                center.removeObserver(self)
                guard let window else { stopped(); return }
                center.addObserver(self, selector: #selector(changed), name: NSWindow.didChangeOcclusionStateNotification, object: window)
                center.addObserver(self, selector: #selector(stopped), name: NSWindow.willCloseNotification, object: window)
                changed()
            }
            @objc func changed() { live?.watch(.mini, window?.occlusionState.contains(.visible) == true) }
            @objc func stopped() { live?.watch(.mini, false) }
        }
        func makeNSView(context: Context) -> Probe {
            let probe = Probe()
            probe.live = live
            return probe
        }
        func updateNSView(_ view: Probe, context: Context) {}
        static func dismantleNSView(_ view: Probe, coordinator: ()) { view.stopped() }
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
    private weak var statusMenu: NSMenu?

    func applicationDidFinishLaunching(_ notification: Notification) {
        for name in [NSWorkspace.screensDidSleepNotification, NSWorkspace.sessionDidResignActiveNotification] {
            NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(lock), name: name, object: nil)
        }
        NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(didWake), name: NSWorkspace.didWakeNotification, object: nil)
        for name in [NSMenu.didBeginTrackingNotification, NSMenu.didEndTrackingNotification] {
            NotificationCenter.default.addObserver(self, selector: #selector(menuTracking), name: name, object: nil)
        }
    }

    @objc private func menuTracking(_ notification: Notification) {
        guard let menu = notification.object as? NSMenu else { return }
        if notification.name == NSMenu.didBeginTrackingNotification {
            guard menu.items.contains(where: { $0.title.hasPrefix("Weave · ") }) else { return }
            statusMenu = menu
            if model?.preferences.locked == false { model?.core.live.watch(.menu, true) }
        } else if menu === statusMenu {
            statusMenu = nil
            model?.core.live.watch(.menu, false)
        }
    }

    @objc private func didWake() { model?.wokeUp() }

    func applicationDidHide(_ notification: Notification) { lock() }

    @objc private func lock() {
        model?.preferences.lock()
        if model?.preferences.locked == true { model?.core.live.watch(.menu, false) }
    }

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
