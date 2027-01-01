import AppKit
import Combine
import LocalAuthentication
import ServiceManagement

/// Appearance, language and app behaviour. Routing and connection choices live in AppModel.
@MainActor
final class AppPreferences: ObservableObject {
    private let defaults: UserDefaults

    @Published var language: WeaveLanguage {
        didSet {
            defaults.set(language.rawValue, forKey: "weave.macos.language")
            Localization.current = language
        }
    }
    @Published var palette: WeavePalette {
        didSet {
            defaults.set(palette.rawValue, forKey: "weave.macos.palette")
            applyPalette()
        }
    }
    @Published private(set) var menuBar: Bool {
        didSet { defaults.set(menuBar, forKey: "weave.macos.menu-bar") }
    }

    /// SwiftUI writes this back while it updates the menu bar, and publishing an unchanged
    /// value redraws the app into writing it again until the stack overflows.
    func setMenuBar(_ value: Bool) {
        guard value != menuBar else { return }
        if !value && startInMenu { startInMenu = false }
        menuBar = value
    }
    @Published private(set) var compactMode: Bool {
        didSet { defaults.set(compactMode, forKey: "weave.macos.compact-mode") }
    }

    /// Pure presentation preference. Switching does not alter the selected
    /// subscription, routing, automatic connection, or menu-bar preference.
    func setCompactMode(_ value: Bool) {
        guard value != compactMode else { return }
        compactMode = value
    }

    @Published var startInMenu: Bool {
        didSet { defaults.set(startInMenu, forKey: "weave.macos.start-in-menu") }
    }
    var canStartInMenu: Bool {
        menuBar && startInMenu && permissionGuideShown && !locked
    }
    @Published var connectAtLaunch: Bool {
        didSet { defaults.set(connectAtLaunch, forKey: "weave.macos.connect-at-launch") }
    }
    /// Hours between automatic subscription updates; zero turns them off.
    @Published var updateHours: Int {
        didSet { defaults.set(updateHours, forKey: "weave.macos.subscription-hours") }
    }
    static let updateChoices = [0, 6, 12, 24, 168]
    /// Connects again when a session ends without the user asking.
    @Published var reconnectOnFailure: Bool {
        didSet { defaults.set(reconnectOnFailure, forKey: "weave.macos.reconnect-on-failure") }
    }
    /// Keeps traffic off the network when the TUN core stops without being asked to.
    @Published var killSwitch: Bool {
        didSet { defaults.set(killSwitch, forKey: "weave.macos.kill-switch") }
    }
    var permissionGuideShown: Bool {
        get { defaults.bool(forKey: "weave.macos.permission-guide") }
        set { defaults.set(newValue, forKey: "weave.macos.permission-guide") }
    }
    @Published private(set) var appLock: Bool
    @Published private(set) var locked: Bool
    @Published private(set) var loginItemMessage = ""

    init(defaults: UserDefaults) {
        self.defaults = defaults
        language = defaults.string(forKey: "weave.macos.language").flatMap(WeaveLanguage.init(rawValue:))
            ?? WeaveLanguage.system(Locale.preferredLanguages)
        palette = defaults.string(forKey: "weave.macos.palette").flatMap(WeavePalette.init(rawValue:)) ?? .system
        menuBar = defaults.object(forKey: "weave.macos.menu-bar") as? Bool ?? true
        compactMode = defaults.bool(forKey: "weave.macos.compact-mode")
        startInMenu = defaults.bool(forKey: "weave.macos.start-in-menu")
        connectAtLaunch = defaults.bool(forKey: "weave.macos.connect-at-launch")
        updateHours = defaults.object(forKey: "weave.macos.subscription-hours") as? Int ?? 24
        reconnectOnFailure = defaults.bool(forKey: "weave.macos.reconnect-on-failure")
        killSwitch = defaults.bool(forKey: "weave.macos.kill-switch")
        let lock = defaults.bool(forKey: "weave.macos.app-lock")
        appLock = lock
        locked = lock
    }

    /// Makes the stored choices take effect; the app calls this once it has a window.
    func apply() {
        Localization.current = language
        applyPalette()
    }

    private func applyPalette() {
        WeavePalette.current = palette
        if palette.art == nil { MonetArt.release() }
        NSApplication.shared.appearance = palette.appearance.flatMap(NSAppearance.init(named:))
    }

    // MARK: Login item

    var opensAtLogin: Bool { SMAppService.mainApp.status == .enabled }

    func setOpensAtLogin(_ enabled: Bool) {
        loginItemMessage = ""
        do {
            if enabled { try SMAppService.mainApp.register() }
            else { try SMAppService.mainApp.unregister() }
        } catch {
            loginItemMessage = error.localizedDescription
        }
        if enabled, SMAppService.mainApp.status == .requiresApproval {
            loginItemMessage = "请在系统设置的“登录项”里允许 Weave"
        }
        objectWillChange.send()
    }

    // MARK: App lock

    /// Turning the lock on or off asks for Touch ID or the login password first.
    func setAppLock(_ enabled: Bool) async {
        guard enabled != appLock, await authenticate() else { return }
        appLock = enabled
        locked = false
        defaults.set(enabled, forKey: "weave.macos.app-lock")
    }

    func lock() {
        if appLock { locked = true }
    }

    func unlock() async {
        if await authenticate() { locked = false }
    }

    private func authenticate() async -> Bool {
        let context = LAContext()
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) else { return false }
        return (try? await context.evaluatePolicy(.deviceOwnerAuthentication,
                                                  localizedReason: L("解锁 Weave"))) == true
    }
}
