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
        WeaveAppDelegate.model = model
    }

    var body: some Scene {
        Window("Weave", id: "main") {
            ContentView()
                .environmentObject(model)
                .environmentObject(model.vault)
                .onAppear {
                    let open = openWindow
                    WindowPresence.shared.openWith { open(id: "main") }
                    WeaveAppDelegate.model = model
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
                          !window.styleMask.contains(.fullScreen) else {
                        WindowPresence.shared.stay()
                        return
                    }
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
            MenuBarStatusLabel(model: model, exit: model.core.live.exit)
        }
    }
}

private struct MenuBarStatusLabel: View {
    @ObservedObject var model: AppModel
    @ObservedObject var exit: LiveMeter.ExitStatus
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        let state = model.connectionPresentation(latency: exit.latency)
        let locked = model.preferences.locked
        Image(systemName: locked ? "lock.fill" : state.state.isConnected
              ? "point.3.filled.connected.trianglepath.dotted" : "point.3.connected.trianglepath.dotted")
            .accessibilityLabel(locked ? "Weave" : "Weave · " + L(state.headline))
            .onAppear {
                // The window may never have been up, when macOS restores an app closed without it.
                let open = openWindow
                WindowPresence.shared.openWith { open(id: "main") }
            }
    }
}

private struct MenuBarMenu: View {
    @ObservedObject var model: AppModel
    @ObservedObject var exit: LiveMeter.ExitStatus
    @ObservedObject var manager: CoreServiceManager
    @Environment(\.openWindow) private var openWindow

    init(model: AppModel) {
        _model = ObservedObject(wrappedValue: model)
        _exit = ObservedObject(wrappedValue: model.core.live.exit)
        _manager = ObservedObject(wrappedValue: model.core.serviceManager)
    }

    var body: some View {
        let core = model.core
        let presentation = model.connectionPresentation(latency: exit.latency)
        Text("Weave · " + L(model.preferences.locked ? "Weave 已上锁" : presentation.headline))
        if !model.preferences.locked {
            if core.state.isConnected {
                LiveRates(live: core.live)
                if !model.reconnectNeeded { Text(model.compactExit) }
            }
            if let note = presentation.note { Text(L(note)) }
            if let reason = presentation.disabledReason { Text(L(reason)) }
            if core.blocking && !core.state.isConnected {
                Text(L("断网保护生效中：除本地网络外已暂停联网"))
            }
            CompactPower(model: model, presentation: presentation)
            if core.state.isConnected {
                Button(L("重新检测延迟")) { core.measureLatency() }
                Button(L("重新连接")) { model.reconnect() }.disabled(manager.busy || model.nodeCacheLoading || model.selectionIssue != nil)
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
        Button(L("打开 Weave")) { WindowPresence.shared.open() }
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
    var compactExit: String {
        if let id = routing.mainGroup, let group = routing.groups.first(where: { $0.id == id }) { return group.name }
        guard let node = selectedNodeName else { return L("自动选择") }
        return selectedSubscription?.settings.aliases[node] ?? ClashNodeNames.display(node)
    }
}

private struct CompactPower: View {
    @ObservedObject var model: AppModel
    let presentation: ConnectionPresentation

    var body: some View {
        Button(L(presentation.action)) { model.toggleConnection() }
            .disabled(!presentation.canToggle)
            .accessibilityHint(L(presentation.disabledReason ?? ""))
            .help(L(presentation.disabledReason ?? presentation.action))
    }
}

/// Same session and trust boundary as the main window. This is an in-app
/// floating utility window, with no shared container or extension entitlement.
struct MiniStatus: View {
    @ObservedObject var model: AppModel
    @ObservedObject var exit: LiveMeter.ExitStatus
    @ObservedObject var manager: CoreServiceManager

    init(model: AppModel) {
        _model = ObservedObject(wrappedValue: model)
        _exit = ObservedObject(wrappedValue: model.core.live.exit)
        _manager = ObservedObject(wrappedValue: model.core.serviceManager)
    }

    var body: some View {
        let presentation = model.connectionPresentation(latency: exit.latency)
        let connected = model.core.state.isConnected
        VStack(alignment: .leading, spacing: 10) {
            if model.preferences.locked {
                HStack {
                    Text(L("Weave 已上锁")).font(.custom("Songti SC", size: 22).weight(.bold))
                    Spacer()
                    openButton
                }
            } else {
                HStack(alignment: .top, spacing: 12) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(L(presentation.headline)).font(.custom("Songti SC", size: 22).weight(.bold)).lineLimit(2)
                        Text(detail(presentation))
                            .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                            .lineLimit(2).truncationMode(.middle)
                            .help(model.core.state == .failed ? L(model.core.message) : "")
                    }
                    Spacer(minLength: 0)
                    Button { model.toggleConnection() } label: {
                        Image(systemName: presentation.canStop ? "stop.fill" : "power")
                            .contentTransition(.symbolEffect(.replace))
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(Color.weaveOnPrimary)
                            .frame(width: 38, height: 38)
                            .background(Color.weavePrimary, in: Circle())
                            .contentShape(Circle())
                    }
                    .buttonStyle(WeaveTapFeedback())
                    .disabled(!presentation.canToggle)
                    .help(L(presentation.disabledReason ?? presentation.action))
                    .accessibilityLabel(L(presentation.action))
                }
                WeaveStrands(stage: HomeDisplay(state: presentation.state).stage, parted: exit.latency == .failed, home: false)
                    .frame(height: 62)
                if let note = presentation.note { SheetNote(text: L(note)) }
                if model.core.blocking && !connected { SheetNote(text: L("断网保护生效中：除本地网络外已暂停联网")) }
                HStack(spacing: 8) {
                    if connected {
                        LiveRates(live: model.core.live).monospacedDigit()
                            .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                            .background(MiniVisibility(live: model.core.live))
                    }
                    Spacer(minLength: 0)
                    if connected, model.reconnectNeeded {
                        Button(L("重新连接")) { model.reconnect() }
                            .disabled(manager.busy || model.nodeCacheLoading || model.selectionIssue != nil)
                    } else if case .ready = model.updater.state {
                        UpdateAction(model: model)
                    }
                    openButton
                }
            }
        }
        .buttonStyle(.weaveSoft)
        .foregroundStyle(Color.weaveInk)
        .padding(16)
        .frame(width: 328, alignment: .leading)
        .background(Color.weavePaper)
        .background(FloatingWindow())
    }

    private func detail(_ presentation: ConnectionPresentation) -> String {
        if model.core.state.isConnected {
            return model.reconnectNeeded ? L("设置已改动，重新连接后生效") : model.compactExit
        }
        if model.core.state == .failed { return L(model.core.message) }
        return L(presentation.disabledReason ?? "准备就绪")
    }

    private var openButton: some View {
        WeaveIconButton(symbol: "macwindow", label: "打开 Weave") { WindowPresence.shared.open() }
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
    /// The app's one model, known before any window is.
    static weak var model: AppModel?
    private var model: AppModel? { Self.model }
    private var terminating = false
    private weak var statusMenu: NSMenu?

    func applicationWillFinishLaunching(_ notification: Notification) {
        guard let preferences = model?.preferences else { return }
        WindowPresence.shared.manageDock(startingInMenu: preferences.canStartInMenu) { [weak preferences] in preferences?.menuBar == true }
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        // macOS can start an app without the window it was quit without, and the library is read behind it.
        Task {
            try? await Task.sleep(for: .seconds(3))
            let presence = WindowPresence.shared
            if presence.mainWindow == nil, !presence.closed, !terminating { presence.open() }
        }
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

    /// Starting Weave again while it runs in the background, or a click on its Dock icon.
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        WindowPresence.shared.open()
        return false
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
