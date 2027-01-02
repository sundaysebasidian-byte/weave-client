import AppKit
import Combine
import WeaveCoreBroker

/// One row of a menu as plain values, so what a menu says can be checked without opening it.
enum MenuRow {
    case text(String)
    case action(String, enabled: Bool = true, key: String = "", modifiers: NSEvent.ModifierFlags = .command, run: @MainActor () -> Void)
    case choice(String, chosen: Bool, run: @MainActor () -> Void)
    case submenu(String, [MenuRow])
    case separator

    var title: String {
        switch self {
        case let .text(title), let .action(title, _, _, _, _), let .choice(title, _, _), let .submenu(title, _): title
        case .separator: ""
        }
    }

    fileprivate var kind: Int {
        switch self {
        case .text: 0
        case .action: 1
        case .choice: 2
        case .submenu: 3
        case .separator: 4
        }
    }
}

/// A menu item that runs a closure.
@MainActor
private final class RowItem: NSMenuItem {
    fileprivate var rowKind = 0
    private var run: (@MainActor () -> Void)?

    convenience init(_ row: MenuRow) {
        self.init(title: "", action: nil, keyEquivalent: "")
        rowKind = row.kind
        show(row)
    }

    func show(_ row: MenuRow) {
        if title != row.title { title = row.title }
        switch row {
        case .text:
            isEnabled = false
        case let .action(_, enabled, key, modifiers, run):
            bind(run)
            if keyEquivalent != key { keyEquivalent = key }
            keyEquivalentModifierMask = modifiers
            isEnabled = enabled
        case let .choice(_, chosen, run):
            bind(run)
            state = chosen ? .on : .off
            isEnabled = true
        case let .submenu(title, rows):
            let menu = submenu ?? NSMenu(title: title)
            menu.autoenablesItems = false
            menu.show(rows)
            if submenu == nil { submenu = menu }
            isEnabled = true
        case .separator: break
        }
    }

    private func bind(_ run: @escaping @MainActor () -> Void) {
        self.run = run
        target = self
        action = #selector(chosen)
    }

    @objc private func chosen() { run?() }
}

extension NSMenu {
    /// Changes the rows in place while their kinds stay the same, so an open menu neither jumps nor
    /// loses the row under the pointer.
    @MainActor func show(_ rows: [MenuRow]) {
        let same = items.count == rows.count && zip(items, rows).allSatisfy { item, row in
            if case .separator = row { return item.isSeparatorItem }
            return (item as? RowItem)?.rowKind == row.kind
        }
        if same {
            for (item, row) in zip(items, rows) { (item as? RowItem)?.show(row) }
            return
        }
        removeAllItems()
        for row in rows {
            if case .separator = row { addItem(.separator()) } else { addItem(RowItem(row)) }
        }
    }
}

// MARK: Menu bar item

/// The menu bar item. Nothing here runs while its menu is closed, except for the icon.
@MainActor
final class StatusItemController: NSObject, NSMenuDelegate {
    private let model: AppModel
    private let windows: AppWindows
    private let presence: WindowPresence
    private let label: MenuBarLabelModel
    private let menu = NSMenu()
    private(set) var item: NSStatusItem?
    private var removal: NSKeyValueObservation?
    private var changes = Set<AnyCancellable>()
    /// What an open menu follows.
    private var open = Set<AnyCancellable>()
    private var refreshing = false

    init(model: AppModel, windows: AppWindows, presence: WindowPresence) {
        self.model = model
        self.windows = windows
        self.presence = presence
        label = MenuBarLabelModel(model: model, exit: model.core.live.exit)
        super.init()
        menu.autoenablesItems = false
        menu.delegate = self
        label.$presentation.sink { [weak self] in self?.draw($0) }.store(in: &changes)
        model.preferences.$menuBar.removeDuplicates().sink { [weak self] in self?.insert($0) }.store(in: &changes)
        model.preferences.$locked.removeDuplicates().filter { $0 }.sink { [weak self] _ in
            self?.model.core.live.watch(.menu, false)
        }.store(in: &changes)
    }

    private func insert(_ shown: Bool) {
        guard shown != (item != nil) else { return }
        guard shown else {
            removal = nil
            if let item { NSStatusBar.system.removeStatusItem(item) }
            item = nil
            return
        }
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        item.behavior = .removalAllowed
        item.menu = menu
        item.isVisible = true
        self.item = item
        draw(label.presentation)
        // Dragged out of the menu bar with the Command key.
        removal = item.observe(\.isVisible, options: .new) { [weak self] _, change in
            guard change.newValue == false else { return }
            Task { @MainActor in
                guard let self, self.item?.isVisible == false else { return }
                self.model.preferences.setMenuBar(false)
            }
        }
    }

    private func draw(_ value: MenuBarLabelPresentation) {
        guard let button = item?.button else { return }
        let words = value.headline.map { "Weave · " + L($0) } ?? "Weave"
        if let image = NSImage(systemSymbolName: value.systemImage, accessibilityDescription: words) {
            image.isTemplate = true
            button.image = image
        }
        button.setAccessibilityLabel(words)
        button.toolTip = words
    }

    // MARK: Menu

    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.userInterfaceLayoutDirection = model.preferences.language == .ar ? .rightToLeft : .leftToRight
        menu.show(Self.rows(model, windows: windows, presence: presence))
    }

    func menuWillOpen(_ menu: NSMenu) {
        let live = model.core.live
        for source in [model.objectWillChange.eraseToAnyPublisher(), live.objectWillChange.eraseToAnyPublisher(),
                       live.exit.objectWillChange.eraseToAnyPublisher(),
                       model.core.serviceManager.objectWillChange.eraseToAnyPublisher()] {
            source.sink { [weak self] in self?.refresh() }.store(in: &open)
        }
        if !model.preferences.locked { live.watch(.menu, true) }
    }

    func menuDidClose(_ menu: NSMenu) {
        open.removeAll()
        model.core.live.watch(.menu, false)
    }

    /// Once for everything that changes in one turn, and after it has changed.
    private func refresh() {
        guard !refreshing else { return }
        refreshing = true
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            self.refreshing = false
            if !self.open.isEmpty { self.menuNeedsUpdate(self.menu) }
        }
    }

    static func rows(_ model: AppModel, windows: AppWindows?, presence: WindowPresence) -> [MenuRow] {
        let core = model.core, connected = core.state.isConnected
        let presentation = model.connectionPresentation(latency: core.live.exit.latency)
        let locked = model.preferences.locked
        var rows: [MenuRow] = [.text("Weave · " + L(locked ? "Weave 已上锁" : presentation.headline))]
        if !locked {
            if connected {
                let reading = core.live.reading
                rows.append(.text("↓ \(HomeDisplay.rate(reading.download))  ↑ \(HomeDisplay.rate(reading.upload))"))
                if !model.reconnectNeeded { rows.append(.text(model.compactExit)) }
            }
            if let note = presentation.note { rows.append(.text(L(note))) }
            if let reason = presentation.disabledReason { rows.append(.text(L(reason))) }
            if core.state == .failed { rows.append(.text(String(L(core.message).prefix(80)))) }
            if core.blocking, !connected { rows.append(.text(L("断网保护生效中：除本地网络外已暂停联网"))) }
            if model.pendingSubscriptionUpdate != nil { rows.append(.text(L("有订阅更新待确认"))) }
            rows.append(.action(L(presentation.action), enabled: presentation.canToggle) { model.toggleConnection() })
            if connected {
                rows.append(.action(L("重新检测延迟")) { core.measureLatency() })
                rows.append(.action(L("重新连接"), enabled: !core.serviceManager.busy && !model.nodeCacheLoading && model.selectionIssue == nil) {
                    model.reconnect()
                })
                rows.append(.submenu(L("定时断开"), timer(model)))
            }
            rows.append(.separator)
            rows.append(.submenu(L("分流模式"), RoutingSettings.Mode.allCases.map { mode in
                .choice(L(mode.title), chosen: model.routing.mode == mode) { model.updateRouting { $0.mode = mode } }
            }))
            if model.reconnectNeeded, connected { rows.append(.text(L("设置已改动，重新连接后生效"))) }
            rows.append(.separator)
            rows += update(model)
            rows.append(.action(L("迷你窗口")) {
                windows?.openMini()
                NSApplication.shared.activate(ignoringOtherApps: true)
            })
        }
        rows.append(.action(L("打开 Weave")) { presence.open() })
        rows.append(.action(L("退出 Weave"), key: "q") { NSApplication.shared.terminate(nil) })
        return rows
    }

    private static func timer(_ model: AppModel) -> [MenuRow] {
        var rows: [MenuRow] = []
        if let date = model.disconnectAt {
            rows.append(.text(L("到 %@ 为止", date.formatted(date: .omitted, time: .shortened))))
        }
        for (title, minutes) in [("不定时", 0), ("30 分钟后", 30), ("1 小时后", 60), ("2 小时后", 120), ("4 小时后", 240)] {
            rows.append(.action(L(title)) { model.scheduleDisconnect(minutes: minutes) })
        }
        return rows
    }

    /// Checking for, fetching or installing a new version: whichever comes next.
    static func update(_ model: AppModel) -> [MenuRow] {
        let updater = model.updater, unlocked = !model.preferences.locked
        switch updater.state {
        case let .ready(version):
            return [.action(L("重启并安装") + " " + version, enabled: unlocked) { updater.installAndRestart() }]
        case .available:
            return [.action(L("打开下载页"), enabled: unlocked) { updater.openReleasePage() }]
        case let .downloading(version): return [.text(L("正在下载 %@", version))]
        case .checking: return [.text(L("正在检查"))]
        default:
            var rows: [MenuRow] = []
            if case .upToDate = updater.state { rows.append(.text(L("已是最新版本"))) }
            if case let .failed(reason) = updater.state { rows.append(.text(reason)) }
            return rows + [.action(L("检查更新"), enabled: unlocked) { Task { await updater.check() } }]
        }
    }
}

// MARK: Main menu

/// The menus at the top of the screen, in the app's own language.
@MainActor
final class MainMenu: NSObject, NSMenuDelegate {
    private let model: AppModel
    private weak var windows: AppWindows?
    private let presence: WindowPresence
    private let app = NSMenu(title: "Weave")
    private let services = NSMenuItem()
    private var changes: AnyCancellable?

    init(model: AppModel, windows: AppWindows, presence: WindowPresence) {
        self.model = model
        self.windows = windows
        self.presence = presence
        super.init()
        app.delegate = self
        services.submenu = NSMenu()
        build()
        changes = model.preferences.$language.removeDuplicates().dropFirst().sink { [weak self] _ in
            // The new language is in place on the next turn.
            DispatchQueue.main.async { self?.build() }
        }
    }

    /// The first menu follows the updater and the lock, so it is filled each time it is needed.
    func menuNeedsUpdate(_ menu: NSMenu) { fillApp() }

    private func fillApp() {
        app.removeAllItems()
        app.addItem(Self.item("关于 Weave", #selector(NSApplication.orderFrontStandardAboutPanel(_:))))
        add(StatusItemController.update(model))
        app.addItem(.separator())
        add([.action(L("设置…"), key: ",") { [weak self] in self?.go(.settings) },
             .action(L("迷你窗口"), key: "m", modifiers: [.command, .shift]) { [weak self] in self?.windows?.openMini() },
             .action(L("立即上锁"), enabled: model.preferences.appLock && !model.preferences.locked,
                     key: "l", modifiers: [.command, .control]) { [weak self] in self?.model.preferences.lock() },
             .separator])
        services.title = L("服务")
        app.addItem(services)
        app.addItem(.separator())
        app.addItem(Self.item("隐藏 Weave", #selector(NSApplication.hide(_:)), "h"))
        app.addItem(Self.item("隐藏其他", #selector(NSApplication.hideOtherApplications(_:)), "h", [.command, .option]))
        app.addItem(Self.item("全部显示", #selector(NSApplication.unhideAllApplications(_:))))
        app.addItem(.separator())
        app.addItem(Self.item("退出 Weave", #selector(NSApplication.terminate(_:)), "q"))
    }

    private func add(_ rows: [MenuRow]) {
        for row in rows {
            if case .separator = row { app.addItem(.separator()) } else { app.addItem(RowItem(row)) }
        }
    }

    private func go(_ page: MacDestination) {
        windows?.navigation.destination = page
        presence.open()
    }

    private func build() {
        app.autoenablesItems = false
        fillApp()
        let file = NSMenu(title: L("文件"))
        file.addItem(Self.item("关闭", #selector(NSWindow.performClose(_:)), "w"))

        let edit = NSMenu(title: L("编辑"))
        edit.addItem(Self.item("撤销", Selector(("undo:")), "z"))
        edit.addItem(Self.item("重做", Selector(("redo:")), "z", [.command, .shift]))
        edit.addItem(.separator())
        edit.addItem(Self.item("剪切", #selector(NSText.cut(_:)), "x"))
        edit.addItem(Self.item("拷贝", #selector(NSText.copy(_:)), "c"))
        edit.addItem(Self.item("粘贴", #selector(NSText.paste(_:)), "v"))
        edit.addItem(Self.item("全选", #selector(NSText.selectAll(_:)), "a"))

        let view = NSMenu(title: L("视图"))
        for (index, page) in MacDestination.allCases.enumerated() {
            view.addItem(RowItem(.action(L(page.rawValue), key: String(index + 1)) { [weak self] in self?.go(page) }))
        }
        view.addItem(.separator())
        view.addItem(Self.item("进入全屏幕", #selector(NSWindow.toggleFullScreen(_:)), "f", [.command, .control]))

        let window = NSMenu(title: L("窗口"))
        window.addItem(Self.item("最小化", #selector(NSWindow.performMiniaturize(_:)), "m"))
        window.addItem(Self.item("缩放", #selector(NSWindow.performZoom(_:))))
        window.addItem(.separator())
        window.addItem(Self.item("前置全部窗口", #selector(NSApplication.arrangeInFront(_:))))

        let bar = NSMenu()
        for menu in [app, file, edit, view, window] {
            menu.supermenu?.items.first { $0.submenu === menu }?.submenu = nil
            let item = NSMenuItem(title: menu.title, action: nil, keyEquivalent: "")
            item.submenu = menu
            bar.addItem(item)
        }
        NSApplication.shared.mainMenu = bar
        NSApplication.shared.servicesMenu = services.submenu
        NSApplication.shared.windowsMenu = window
    }

    private static func item(_ title: String, _ action: Selector, _ key: String = "",
                             _ modifiers: NSEvent.ModifierFlags = .command) -> NSMenuItem {
        let item = NSMenuItem(title: L(title), action: action, keyEquivalent: key)
        item.keyEquivalentModifierMask = modifiers
        return item
    }
}

extension AppModel {
    /// The exit in a few words, for the places that have one line for it.
    var compactExit: String {
        if let id = routing.mainGroup, let group = routing.groups.first(where: { $0.id == id }) { return group.name }
        guard let node = selectedNodeName else { return L("自动选择") }
        return selectedSubscription?.settings.aliases[node] ?? ClashNodeNames.display(node)
    }
}
