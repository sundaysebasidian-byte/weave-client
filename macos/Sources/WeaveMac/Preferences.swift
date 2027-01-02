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
        if !value && lightweightStartup { setLightweightStartup(false) }
        menuBar = value
        // The icon in the Dock is the way back to a closed window once this one is gone.
        WindowPresence.shared.updateDock()
    }
    @Published var startInMenu: Bool {
        didSet { defaults.set(startInMenu, forKey: "weave.macos.start-in-menu") }
    }
    var canStartInMenu: Bool {
        menuBar && startInMenu && permissionGuideShown && !locked
    }
    /// Explicit cold-start choice; it is separate from the older open-then-close behavior.
    /// Its effect begins at the next application launch.
    @Published private(set) var lightweightStartup: Bool
    var canEnableLightweightStartup: Bool { menuBar && permissionGuideShown && !appLock }
    func setLightweightStartup(_ value: Bool) {
        guard value != lightweightStartup, !value || canEnableLightweightStartup else { return }
        lightweightStartup = value
        defaults.set(value, forKey: LightweightLaunchPolicy.preferenceKey)
        defaults.removeObject(forKey: LightweightLaunchPolicy.qualifiedBinaryKey)
    }

    /// Record the exact executable only after a successful full-mode library
    /// opening or an explicit opt-in from the full Settings UI. An upgrade
    /// remains opted in but must first use ordinary startup for Keychain consent.
    func qualifyLightweightStartup(healthyLibrary: Bool,
                                   binaryIdentity: () -> String? = { LightweightLaunchPolicy.currentBinaryIdentity() }) {
        guard lightweightStartup, canEnableLightweightStartup, healthyLibrary,
              let identity = binaryIdentity(), LightweightLaunchPolicy.validIdentity(identity) else { return }
        defaults.set(identity, forKey: LightweightLaunchPolicy.qualifiedBinaryKey)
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
        startInMenu = defaults.bool(forKey: "weave.macos.start-in-menu")
        lightweightStartup = defaults.bool(forKey: LightweightLaunchPolicy.preferenceKey)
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
        if enabled { setLightweightStartup(false) }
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
