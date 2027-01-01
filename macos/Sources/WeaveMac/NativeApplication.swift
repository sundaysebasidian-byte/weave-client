import AppKit
import Combine
import SwiftUI

/// Presentation-only decisions used by the actual application host. There is
/// exactly one AppModel and one core/session owner throughout every transition.
struct PresentationLifetime: Equatable {
    enum Startup: Equatable { case full, menu, compact }

    static func startup(compact: Bool, guideShown: Bool, startInMenu: Bool) -> Startup {
        if !guideShown { return .full }
        if compact { return .compact }
        return startInMenu ? .menu : .full
    }

    static func hasStatusItem(compact: Bool, preference: Bool) -> Bool { compact || preference }
    static func mayReleaseWindows(mainBusy: Bool, miniBusy: Bool, libraryReady: Bool) -> Bool {
        libraryReady && !mainBusy && !miniBusy
    }

    /// The native menu stays correct while it is tracking; a state change must
    /// not leave an enabled stale "取消连接" or an obsolete failure explanation.
    @MainActor static func updateMenuPresentation(_ state: ConnectionPresentation, power: NSMenuItem?,
                                                  note: NSMenuItem?, reason: NSMenuItem?) {
        menuRow(power, title: L(state.action), enabled: state.canToggle)
        menuRow(note, title: state.note.map { L($0) }, enabled: false)
        menuRow(reason, title: state.disabledReason.map { L($0) }, enabled: false)
    }

    /// In native menu tracking, only update existing rows rather than rebuilding
    /// the menu under the pointer. Do not leave stale speed, exit, or controls
    /// enabled when the real connection changed while the user was reading it.
    @MainActor static func menuRow(_ item: NSMenuItem?, title: String?, enabled: Bool? = nil,
                                  tooltip: String? = nil) {
        guard let item else { return }
        let titleValue = title ?? ""
        if item.title != titleValue { item.title = titleValue }
        if item.isHidden != (title == nil) { item.isHidden = title == nil }
        if let enabled, item.isEnabled != enabled { item.isEnabled = enabled }
        if item.toolTip != tooltip { item.toolTip = tooltip }
    }

    @MainActor static func updateConnectedRows(connected: Bool, reconnectNeeded: Bool, canReconnect: Bool,
                                              rate: String, exit: String, scheduled: String?, blocking: Bool,
                                              rateRow: NSMenuItem?, exitRow: NSMenuItem?,
                                              latencyRow: NSMenuItem?, reconnectRow: NSMenuItem?,
                                              timerRow: NSMenuItem?, timerDateRow: NSMenuItem?,
                                              changedRow: NSMenuItem?, blockRow: NSMenuItem?, unblockRow: NSMenuItem?) {
        menuRow(rateRow, title: connected ? rate : nil, enabled: false)
        menuRow(exitRow, title: connected && !reconnectNeeded ? exit : nil, enabled: false)
        menuRow(latencyRow, title: connected ? L("重新检测延迟") : nil, enabled: connected)
        menuRow(reconnectRow, title: connected ? L("重新连接") : nil, enabled: connected && canReconnect)
        menuRow(timerRow, title: connected ? L("定时断开") : nil, enabled: connected)
        menuRow(timerDateRow, title: connected ? scheduled : nil, enabled: false)
        menuRow(changedRow, title: connected && reconnectNeeded ? L("设置已改动，重新连接后生效") : nil, enabled: false)
        menuRow(blockRow, title: blocking && !connected ? L("断网保护生效中：除本地网络外已暂停联网") : nil, enabled: false)
        menuRow(unblockRow, title: blocking && !connected ? L("解除") : nil, enabled: blocking && !connected)
    }

    @MainActor static func updateVersionRows(_ state: AppUpdater.State, action: NSMenuItem?, detail: NSMenuItem?) {
        switch state {
        case .ready(let version):
            menuRow(action, title: L("重启并安装") + " " + version, enabled: true)
            menuRow(detail, title: nil, enabled: false)
        case .available:
            menuRow(action, title: L("打开下载页"), enabled: true)
            menuRow(detail, title: nil, enabled: false)
        case .downloading(let version):
            menuRow(action, title: L("正在下载 %@", version), enabled: false)
            menuRow(detail, title: nil, enabled: false)
        case .checking:
            menuRow(action, title: L("正在检查"), enabled: false)
            menuRow(detail, title: nil, enabled: false)
        case .upToDate:
            menuRow(action, title: L("检查更新"), enabled: true)
            menuRow(detail, title: L("已是最新版本"), enabled: false)
        case .failed(let reason):
            menuRow(action, title: L("检查更新"), enabled: true)
            let oneLine = reason.split(whereSeparator: \.isNewline).joined(separator: " ")
            let shown = String(oneLine.prefix(100)) + (oneLine.count > 100 ? "…" : "")
            menuRow(detail, title: shown.isEmpty ? L("检查更新") : shown, enabled: false, tooltip: reason)
        case .idle:
            menuRow(action, title: L("检查更新"), enabled: true)
            menuRow(detail, title: nil, enabled: false)
        }
    }

    @MainActor static func retireWindowContents(_ window: NSWindow) {
        window.contentViewController = nil
        window.contentView = nil
        window.delegate = nil
    }
}

@main
@MainActor
enum WeaveApplication {
    static func main() {
        let app = NSApplication.shared
        let delegate = WeaveAppDelegate()
        app.delegate = delegate
        app.run()
        withExtendedLifetime(delegate) {}
    }
}

/// Use native status/menu ownership and create SwiftUI hosting views only
/// on an explicit UI presentation. The compact cold-start has no main or
/// Mini hosting controller, not even an invisible transparent window.
@MainActor
final class WeaveAppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate, NSMenuDelegate, NSMenuItemValidation {
    private(set) var model: AppModel?
    private var mainWindow: NSWindow?
    private var miniWindow: NSWindow?
    private var statusItem: NSStatusItem?
    private var statusMenu: NSMenu?
    private var headlineRow: NSMenuItem?
    private var rateRow: NSMenuItem?
    private var powerRow: NSMenuItem?
    private var noteRow: NSMenuItem?
    private var reasonRow: NSMenuItem?
    private var exitRow: NSMenuItem?
    private var latencyRow: NSMenuItem?
    private var reconnectRow: NSMenuItem?
    private var timerRow: NSMenuItem?
    private var timerDateRow: NSMenuItem?
    private var changedRow: NSMenuItem?
    private var blockRow: NSMenuItem?
    private var unblockRow: NSMenuItem?
    private var statusUpdateRow: NSMenuItem?
    private var statusUpdateDetailRow: NSMenuItem?
    private var shownSymbol = ""
    private var shownAccessibility = ""
    private var menuLanguage: WeaveLanguage?
    private weak var updateMenuItem: NSMenuItem?
    private var menuTracking = false
    private var refreshScheduled = false
    private var terminating = false
    private var started = false
    private var cancellables = Set<AnyCancellable>()

    func applicationDidFinishLaunching(_ notification: Notification) {
        guard !started else { return }
        started = true
        let model = AppModel()
        self.model = model
        model.requestCompactMode = { [weak self] enabled in self?.setCompactMode(enabled) ?? false }
        model.preferences.apply()
        let preferences = model.preferences
        let startup = PresentationLifetime.startup(compact: preferences.compactMode,
                                                    guideShown: preferences.permissionGuideShown,
                                                    startInMenu: preferences.canStartInMenu)
        // First launch must retain the existing visible permission/keychain guide.
        if startup == .full, preferences.compactMode { preferences.setCompactMode(false) }
        if startup != .compact { installAppMenu() }
        refreshStatusItem()
        NSApp.setActivationPolicy(startup == .compact ? .accessory : .regular)
        if startup == .full { showMain() }
        else { WindowPresence.shared.startWithoutWindow() }
        model.startAutomaticUpdates()
        model.objectWillChange.sink { [weak self] in self?.scheduleRefresh() }.store(in: &cancellables)
        model.core.live.exit.objectWillChange.sink { [weak self] in self?.scheduleRefresh() }.store(in: &cancellables)
        model.core.live.objectWillChange.sink { [weak self] in
            if self?.menuTracking == true { self?.scheduleRefresh() }
        }.store(in: &cancellables)
        for name in [NSWorkspace.screensDidSleepNotification, NSWorkspace.sessionDidResignActiveNotification] {
            NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(lock), name: name, object: nil)
        }
        NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(didWake),
                                                          name: NSWorkspace.didWakeNotification, object: nil)
        // First-launch prompt explanation is drawn before keychain access.
        Task { @MainActor [weak self, weak model] in
            try? await Task.sleep(for: .milliseconds(300))
            guard let self, let model, !self.terminating else { return }
            await model.openLibraryForPresentation()
            guard !self.terminating else { return }
            // The ordinary start-in-menu option must not strand a new/locked/broken
            // library. Compact is an explicit choice and retains an Open Weave action.
            if startup == .menu, (model.vault.isReadOnly || model.subscriptions.isEmpty) {
                self.showMain()
            }
            self.refreshStatusItem()
        }
    }

    private var canEnterCompact: Bool {
        guard let model, !model.preferences.locked, !terminating else { return false }
        func busy(_ window: NSWindow?) -> Bool {
            guard let window else { return false }
            return window.attachedSheet != nil || window.styleMask.contains(.fullScreen)
        }
        return PresentationLifetime.mayReleaseWindows(mainBusy: busy(mainWindow), miniBusy: busy(miniWindow),
                    libraryReady: model.vault.isLoaded && !model.vault.isReadOnly)
    }

    @discardableResult
    private func setCompactMode(_ enabled: Bool) -> Bool {
        guard let model, !terminating else { return false }
        if enabled == model.preferences.compactMode { return true }
        if enabled {
            guard canEnterCompact else { return false }
            // Set the persisted mode before close callbacks, keeping the native
            // status entry reachable even when the ordinary menu preference is off.
            model.preferences.setCompactMode(true)
            refreshStatusItem()
            miniWindow?.close()
            mainWindow?.close()
            if !WindowPresence.shared.closed { WindowPresence.shared.close() }
            MonetArt.release()
            NSApp.setActivationPolicy(.accessory)
            releaseOrdinaryAppMenu()
            if model.preferences.appLock { lock() }
        } else {
            model.preferences.setCompactMode(false)
            NSApp.setActivationPolicy(.regular)
            showMain()
            refreshStatusItem()
        }
        return true
    }

    private func showMain() {
        guard let model, !terminating else { return }
        if model.preferences.compactMode {
            setCompactMode(false)
            return
        }
        NSApp.setActivationPolicy(.regular)
        if menuLanguage == nil { installAppMenu() }
        if let window = mainWindow {
            window.makeKeyAndOrderFront(nil)
        } else {
            WindowPresence.shared.shown(true)
            let controller = NSHostingController(rootView: ContentView()
                .environmentObject(model).environmentObject(model.vault))
            let window = NSWindow(contentViewController: controller)
            window.title = "Weave"
            window.identifier = NSUserInterfaceItemIdentifier("weave.main")
            window.styleMask = [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView]
            window.isReleasedWhenClosed = false
            window.isRestorable = false
            window.contentMinSize = NSSize(width: 900, height: 620)
            window.setContentSize(NSSize(width: 1080, height: 720))
            if !window.setFrameUsingName("Weave.main") { window.center() }
            window.setFrameAutosaveName("Weave.main")
            window.delegate = self
            mainWindow = window
            window.makeKeyAndOrderFront(nil)
        }
        NSApp.activate(ignoringOtherApps: true)
    }

    private func showMini() {
        guard let model, !model.preferences.compactMode, !model.preferences.locked, !terminating else { return }
        if let window = miniWindow {
            window.makeKeyAndOrderFront(nil)
        } else {
            let controller = NSHostingController(rootView: MiniStatus(model: model) { [weak self] in self?.showMain() })
            let window = NSWindow(contentViewController: controller)
            window.title = "Weave · " + L("迷你窗口")
            window.identifier = NSUserInterfaceItemIdentifier("weave.mini")
            window.styleMask = [.titled, .closable, .miniaturizable]
            window.isReleasedWhenClosed = false
            window.isRestorable = false
            window.level = .floating
            window.delegate = self
            window.center()
            miniWindow = window
            window.makeKeyAndOrderFront(nil)
        }
        NSApp.activate(ignoringOtherApps: true)
    }

    func windowWillClose(_ notification: Notification) {
        guard let window = notification.object as? NSWindow else { return }
        if window === mainWindow {
            mainWindow = nil
            WindowPresence.shared.mainWindow = nil
            WindowPresence.shared.close()
            model?.core.live.watch(.home, false)
        } else if window === miniWindow {
            miniWindow = nil
            model?.core.live.watch(.mini, false)
        } else { return }
        // Window content owns costly render tree resources. Release it on close
        // rather than keeping a hidden hosting view or a cached CG image.
        PresentationLifetime.retireWindowContents(window)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        showMain()
        return false
    }

    private func scheduleRefresh() {
        guard !refreshScheduled else { return }
        refreshScheduled = true
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            self.refreshScheduled = false
            guard !self.terminating else { return }
            self.refreshStatusItem()
            self.refreshAppMenu()
            if self.menuTracking { self.refreshVisibleMenuRows() }
        }
    }

    private func refreshStatusItem() {
        guard let model else { return }
        let preferences = model.preferences
        if !PresentationLifetime.hasStatusItem(compact: preferences.compactMode, preference: preferences.menuBar) {
            statusMenu?.cancelTracking()
            if let item = statusItem { NSStatusBar.system.removeStatusItem(item) }
            statusItem = nil
            statusMenu = nil
            menuTracking = false
            clearStatusRows()
            shownSymbol = ""
            shownAccessibility = ""
            model.core.live.watch(.menu, false)
            return
        }
        if statusItem == nil {
            let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
            let menu = NSMenu(title: "Weave")
            menu.autoenablesItems = false
            menu.delegate = self
            item.menu = menu
            statusItem = item
            statusMenu = menu
            menuNeedsUpdate(menu)
        }
        let state = model.connectionPresentation(latency: model.core.live.exit.latency)
        let symbol = preferences.locked ? "lock.fill" : state.state.isConnected
            ? "point.3.filled.connected.trianglepath.dotted" : "point.3.connected.trianglepath.dotted"
        let accessible = preferences.locked ? "Weave" : "Weave · " + L(state.headline)
        if symbol != shownSymbol {
            statusItem?.button?.image = NSImage(systemSymbolName: symbol, accessibilityDescription: "Weave")
            statusItem?.button?.image?.isTemplate = true
            shownSymbol = symbol
        }
        if accessible != shownAccessibility {
            statusItem?.button?.setAccessibilityLabel(accessible)
            shownAccessibility = accessible
        }
    }

    private enum Action {
        case open, mini, compact, quit, lock, toggle, reconnect, latency, unblock
        case update
        case disconnect(Int), mode(RoutingSettings.Mode)
        case subscription(UUID), node(UUID, String?), group(UUID?)
    }

    private func add(_ menu: NSMenu, _ title: String, _ action: Action? = nil,
                     enabled: Bool = true, checked: Bool = false, key: String = "") -> NSMenuItem {
        let item = NSMenuItem(title: title, action: nil, keyEquivalent: key)
        if let action {
            item.action = #selector(handleWeaveMenuAction(_:))
            item.target = self
            item.representedObject = action
        }
        item.isEnabled = item.action != nil && enabled
        item.state = checked ? .on : .off
        menu.addItem(item)
        return item
    }

    private func submenu(_ menu: NSMenu, _ title: String) -> NSMenu {
        let item = NSMenuItem(title: title, action: nil, keyEquivalent: "")
        let child = NSMenu(title: title)
        child.autoenablesItems = false
        item.submenu = child
        item.isEnabled = true
        menu.addItem(item)
        return child
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        guard menu === statusMenu, let model else { return }
        menu.removeAllItems()
        clearStatusRows()
        let locked = model.preferences.locked
        let state = model.connectionPresentation(latency: model.core.live.exit.latency)
        headlineRow = add(menu, "Weave · " + L(locked ? "Weave 已上锁" : state.headline))
        if !locked {
            rateRow = add(menu, "")
            exitRow = add(menu, "")
            noteRow = add(menu, "")
            reasonRow = add(menu, "")
            blockRow = add(menu, "")
            unblockRow = add(menu, L("解除"), .unblock)
            powerRow = add(menu, L(state.action), .toggle, enabled: state.canToggle)
            latencyRow = add(menu, L("重新检测延迟"), .latency)
            reconnectRow = add(menu, L("重新连接"), .reconnect)
            let timer = submenu(menu, L("定时断开"))
            timerRow = menu.items.last
            timerDateRow = add(timer, "")
            for (minutes, title) in [(0,"不定时"),(30,"30 分钟后"),(60,"1 小时后"),(120,"2 小时后"),(240,"4 小时后")] {
                _ = add(timer, L(title), .disconnect(minutes))
            }
            menu.addItem(.separator())
            let modes = submenu(menu, L("分流模式"))
            for mode in RoutingSettings.Mode.allCases {
                _ = add(modes, L(mode.title), .mode(mode), checked: model.routing.mode == mode)
            }
            if model.vault.isLoaded && !model.vault.isReadOnly && !model.nodeCacheLoading {
                // Bound the quick menu; the full list remains in the ordinary
                // view, so huge provider sets do not create thousands of menu items.
                let subscriptions = submenu(menu, L("订阅"))
                for value in model.subscriptions.prefix(24) {
                    _ = add(subscriptions, value.name, .subscription(value.id), checked: model.selectedSubscriptionID == value.id)
                }
                if model.subscriptions.count > 24 { _ = add(subscriptions, L("打开 Weave"), .open) }
                if let id = model.selectedSubscriptionID {
                    let nodes = submenu(menu, L("选择节点"))
                    _ = add(nodes, L("自动选择"), .node(id, nil), checked: model.selectedNodeName == nil && model.routing.mainGroup == nil)
                    for value in model.selectedNodes.prefix(24) {
                        _ = add(nodes, model.selectedSubscription?.settings.aliases[value] ?? ClashNodeNames.display(value),
                                .node(id, value), checked: model.selectedNodeName == value && model.routing.mainGroup == nil)
                    }
                    if model.selectedNodes.count > 24 { _ = add(nodes, L("打开 Weave"), .open) }
                }
                if !model.routing.groups.isEmpty {
                    let groups = submenu(menu, L("策略组"))
                    for group in model.routing.groups.prefix(24) {
                        _ = add(groups, group.name, .group(group.id), checked: model.routing.mainGroup == group.id)
                    }
                    if model.routing.groups.count > 24 { _ = add(groups, L("打开 Weave"), .open) }
                }
            }
            changedRow = add(menu, "")
            menu.addItem(.separator())
            statusUpdateDetailRow = add(menu, "")
            // One existing action dispatches against the current updater state
            // even if the check completes while the native menu is tracking.
            statusUpdateRow = add(menu, L("检查更新"), .update)
            refreshVisibleMenuRows()
            if !model.preferences.compactMode {
                _ = add(menu, L("迷你窗口"), .mini)
                _ = add(menu, L("进入精简模式"), .compact, enabled: canEnterCompact)
            }
        }
        _ = add(menu, L("打开 Weave"), .open)
        _ = add(menu, L("退出 Weave"), .quit, key: "q")
    }

    private static func rates(_ value: LiveReading) -> String {
        "↓ \(HomeDisplay.rate(value.download))  ↑ \(HomeDisplay.rate(value.upload))"
    }

    private func refreshVisibleMenuRows() {
        guard let model, !model.preferences.locked else { return }
        let state = model.connectionPresentation(latency: model.core.live.exit.latency)
        PresentationLifetime.menuRow(headlineRow, title: "Weave · " + L(state.headline), enabled: false)
        PresentationLifetime.updateMenuPresentation(state, power: powerRow, note: noteRow, reason: reasonRow)
        PresentationLifetime.updateConnectedRows(connected: model.core.state.isConnected,
            reconnectNeeded: model.reconnectNeeded, canReconnect: canReconnect(model),
            rate: Self.rates(model.core.live.reading), exit: model.compactExit,
            scheduled: model.disconnectAt?.formatted(date: .omitted, time: .shortened), blocking: model.core.blocking,
            rateRow: rateRow, exitRow: exitRow, latencyRow: latencyRow, reconnectRow: reconnectRow,
            timerRow: timerRow, timerDateRow: timerDateRow, changedRow: changedRow,
            blockRow: blockRow, unblockRow: unblockRow)
        PresentationLifetime.updateVersionRows(model.updater.state, action: statusUpdateRow, detail: statusUpdateDetailRow)
    }

    private func clearStatusRows() {
        headlineRow = nil
        rateRow = nil
        powerRow = nil
        noteRow = nil
        reasonRow = nil
        exitRow = nil
        latencyRow = nil
        reconnectRow = nil
        timerRow = nil
        timerDateRow = nil
        changedRow = nil
        blockRow = nil
        unblockRow = nil
        statusUpdateRow = nil
        statusUpdateDetailRow = nil
    }

    func menuWillOpen(_ menu: NSMenu) {
        guard menu === statusMenu, let model else { return }
        menuTracking = true
        if !model.preferences.locked { model.core.live.watch(.menu, true) }
    }

    func menuDidClose(_ menu: NSMenu) {
        guard menu === statusMenu else { return }
        menuTracking = false
        model?.core.live.watch(.menu, false)
        clearStatusRows()
    }

    private func canReconnect(_ model: AppModel) -> Bool {
        model.core.state.isConnected && !model.core.serviceManager.busy &&
        !model.nodeCacheLoading && model.selectionIssue == nil
    }

    @objc private func handleWeaveMenuAction(_ item: NSMenuItem) {
        guard let action = item.representedObject as? Action, let model, !terminating else { return }
        switch action {
        case .open: showMain(); return
        case .quit: NSApp.terminate(nil); return
        case .lock: lock(); return
        default: break
        }
        guard !model.preferences.locked else { return }
        switch action {
        case .mini: showMini()
        case .compact: setCompactMode(true)
        case .toggle:
            if model.connectionPresentation(latency: model.core.live.exit.latency).canToggle { model.toggleConnection() }
        case .reconnect: if canReconnect(model) { model.reconnect() }
        case .latency: if model.core.state.isConnected { model.core.measureLatency() }
        case .unblock: if model.core.blocking { model.releaseBlock() }
        case .update:
            switch model.updater.state {
            case .ready: model.updater.installAndRestart()
            case .available: model.updater.openReleasePage()
            case .checking, .downloading: break
            default: Task { await model.updater.check() }
            }
        case .disconnect(let minutes):
            if model.core.state.isConnected { model.scheduleDisconnect(minutes: minutes) }
        case .mode(let mode): model.updateRouting { $0.mode = mode }
        case .subscription(let id):
            if model.subscriptions.contains(where: { $0.id == id }) { model.selectSubscription(id) }
        case .node(let id, let name):
            if model.selectedSubscriptionID == id, !model.nodeCacheLoading,
               name.map({ model.selectedNodes.contains($0) }) ?? true { model.selectNode(name) }
        case .group(let id):
            if id == nil || model.routing.groups.contains(where: { $0.id == id }) { model.setMainGroup(id) }
        case .open, .quit, .lock: break
        }
    }

    func validateMenuItem(_ item: NSMenuItem) -> Bool {
        guard let model, let action = item.representedObject as? Action else { return true }
        switch action {
        case .open, .quit: return true
        case .lock: return model.preferences.appLock
        case .mini: return !model.preferences.compactMode && !model.preferences.locked
        case .compact: return canEnterCompact
        case .update:
            if model.preferences.locked { return false }
            switch model.updater.state { case .checking, .downloading: return false; default: return true }
        default: return !model.preferences.locked
        }
    }

    private func installAppMenu() {
        let bar = NSMenu()
        func top(_ title: String) -> NSMenu {
            let item = NSMenuItem()
            let menu = NSMenu(title: title)
            item.submenu = menu
            bar.addItem(item)
            return menu
        }
        func standard(_ menu: NSMenu, _ title: String, _ selector: Selector, _ key: String = "",
                      _ modifiers: NSEvent.ModifierFlags = .command) {
            let item = NSMenuItem(title: title, action: selector, keyEquivalent: key)
            item.keyEquivalentModifierMask = modifiers
            menu.addItem(item)
        }
        let app = top("Weave")
        standard(app, L("关于") + " Weave", #selector(NSApplication.orderFrontStandardAboutPanel(_:)))
        updateMenuItem = add(app, L("检查更新"), .update)
        app.addItem(.separator())
        standard(app, L("隐藏") + " Weave", #selector(NSApplication.hide(_:)), "h")
        standard(app, L("隐藏其他应用"), #selector(NSApplication.hideOtherApplications(_:)), "h", [.command,.option])
        standard(app, L("显示全部"), #selector(NSApplication.unhideAllApplications(_:)))
        app.addItem(.separator())
        _ = add(app, L("退出 Weave"), .quit, key: "q")
        let edit = top(L("编辑"))
        standard(edit,L("撤销"),Selector(("undo:")),"z")
        standard(edit,L("重做"),Selector(("redo:")),"z",[.command,.shift])
        edit.addItem(.separator())
        standard(edit,L("剪切"),#selector(NSText.cut(_:)),"x")
        standard(edit,L("复制"),#selector(NSText.copy(_:)),"c")
        standard(edit,L("粘贴"),#selector(NSText.paste(_:)),"v")
        standard(edit,L("全选"),#selector(NSText.selectAll(_:)),"a")
        let windows = top(L("窗口"))
        standard(windows,L("关闭"),#selector(NSWindow.performClose(_:)),"w")
        standard(windows,L("最小化"),#selector(NSWindow.performMiniaturize(_:)),"m")
        let mini = add(windows,L("迷你窗口"),.mini,key:"m")
        mini.keyEquivalentModifierMask = [.command,.shift]
        let lockItem = add(windows,L("立即上锁"),.lock,key:"l")
        lockItem.keyEquivalentModifierMask = [.command,.control]
        _ = add(windows,L("进入精简模式"),.compact)
        NSApp.windowsMenu = windows
        NSApp.mainMenu = bar
        menuLanguage = model?.preferences.language
        refreshAppMenu()
    }

    private func releaseOrdinaryAppMenu() {
        guard menuLanguage != nil else { return }
        NSApp.windowsMenu = nil
        NSApp.mainMenu = nil
        menuLanguage = nil
        updateMenuItem = nil
    }

    private func refreshAppMenu() {
        guard let model, !model.preferences.compactMode else { return }
        if menuLanguage != model.preferences.language { installAppMenu(); return }
        let title: String
        switch model.updater.state {
        case .ready(let version): title = L("重启并安装") + " " + version
        case .available: title = L("打开下载页")
        case .checking: title = L("正在检查")
        case .downloading(let version): title = L("正在下载 %@", version)
        default: title = L("检查更新")
        }
        if updateMenuItem?.title != title { updateMenuItem?.title = title }
    }

    @objc private func didWake() { model?.wokeUp() }
    func applicationDidHide(_ notification: Notification) { lock() }

    @objc private func lock() {
        model?.preferences.lock()
        if model?.preferences.locked == true {
            statusMenu?.cancelTracking()
            if let menu = statusMenu { menuNeedsUpdate(menu) }
            model?.core.live.watch(.menu, false)
        }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        guard let preferences = model?.preferences else { return true }
        return !PresentationLifetime.hasStatusItem(compact: preferences.compactMode, preference: preferences.menuBar)
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        guard let model else { return .terminateNow }
        guard !terminating else { return .terminateLater }
        terminating = true
        // Native menu tracking runs a modal event loop. Retire only this
        // app's own menu and watcher before awaiting ordinary shutdown.
        statusMenu?.cancelTracking()
        menuTracking = false
        model.core.live.watch(.menu, false)
        clearStatusRows()
        Task {
            await model.shutdown()
            sender.reply(toApplicationShouldTerminate: true)
        }
        return .terminateLater
    }
}
