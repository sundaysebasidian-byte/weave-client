import AppKit
import Combine
import CryptoKit
import Foundation
import SwiftUI

/// No migration from the existing start-in-menu toggle. Screen suppression is only
/// supported from macOS 15 and never overrides onboarding, locking or a disabled menu.
enum LightweightLaunchPolicy {
    static let preferenceKey = "weave.macos.lightweight-startup"
    static let qualifiedBinaryKey = "weave.macos.lightweight-qualified-binary"

    static func useColdStartup(defaults: UserDefaults, supported: Bool,
                               binaryIdentity: () -> String? = { currentBinaryIdentity() }) -> Bool {
        guard supported && defaults.bool(forKey: preferenceKey)
            && (defaults.object(forKey: "weave.macos.menu-bar") as? Bool ?? true)
            && defaults.bool(forKey: "weave.macos.permission-guide")
            && !defaults.bool(forKey: "weave.macos.app-lock") else { return false }
        guard let recorded = defaults.string(forKey: qualifiedBinaryKey), validIdentity(recorded),
              let current = binaryIdentity(), validIdentity(current) else { return false }
        return recorded == current
    }

    /// Keep the older open-then-close choice on ordinary startup, except when
    /// an explicit cold attempt must take the visible qualification fallback.
    static func startsInMenuForPresentation(legacy: Bool, explicitColdPreference: Bool,
                                            supported: Bool, coldScene: Bool) -> Bool {
        if coldScene { return supported }
        return legacy && !(supported && explicitColdPreference)
    }

    static func validIdentity(_ value: String) -> Bool {
        value.utf8.count == 64 && value.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }

    /// A changed executable, including a newly signed/rebuilt binary with the
    /// same displayed version, requires the normal visible first startup. Use
    /// bounded streaming; no certificate/key export or whole-file allocation.
    // Capture before App.main starts: a later updater replacing the on-disk
    // app cannot silently qualify the new executable for this running process.
    private static let entryBinaryIdentity = fingerprintBinary(at: Bundle.main.executableURL)
    static func currentBinaryIdentity() -> String? { entryBinaryIdentity }

    static func fingerprintBinary(at url: URL?) -> String? {
        guard let url, let handle = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? handle.close() }
        var digest = SHA256()
        var hasBytes = false
        do {
            while let data = try handle.read(upToCount: 64 * 1024), !data.isEmpty {
                digest.update(data: data)
                hasBytes = true
            }
            guard hasBytes else { return nil }
            return digest.finalize().map { String(format: "%02x", $0) }.joined()
        } catch { return nil }
    }

    static func needsFullInterface(loaded: Bool, readOnly: Bool, hasSubscriptions: Bool) -> Bool {
        !loaded || readOnly || !hasSubscriptions
    }
}

/// The exact successfully read values, handed once to the one AppModel.
/// This operation is strictly noninteracting and never creates storage. Failure
/// selects the original ordinary entry before any interactive read; the saved
/// preference is unchanged. The candidate vault is discarded on an override error.
@MainActor
struct LightweightPreparedStartup {
    let vault: SubscriptionVault
    let overrideText: String

    static func prepare(directory: URL? = nil,
                        keyStore: any SubscriptionKeyStore = KeychainSubscriptionKeyStore.coldReadOnly(),
                        readOverride: () -> String? = {
                            SecretStore(service: "io.weave.client.macos.override").readForColdStartup("config")
                        }) -> Self? {
        let vault = SubscriptionVault(directory: directory, keyStore: keyStore, loadNow: false)
        guard vault.loadExistingForColdStartup(), let overrideText = readOverride(),
              overrideText.isEmpty || (try? JSONDecoder().decode(OverrideSettings.self,
                                                                  from: Data(overrideText.utf8))) != nil else { return nil }
        return Self(vault: vault, overrideText: overrideText)
    }
}

/// Native, not SwiftUI construction/onAppear. The ordinary fallback for
/// explicit cold opt-in also observes this before its first interactive read.
@MainActor
enum LightweightMainVisibility {
    static var isVisible: Bool {
        WindowPresence.shared.mainWindow.map {
            $0.isVisible && !$0.isMiniaturized && $0.occlusionState.contains(.visible)
        } ?? false
    }
}

/// Pure lifecycle gate. Requesting a window is not evidence that one appeared;
/// keep the menu accessible until the native main-window witness confirms it.
struct LightweightPresentationState {
    private(set) var mainRequested = false
    private(set) var mainPresented = false
    private(set) var pendingOpen = false
    private(set) var opening = false

    mutating func prepareMain() { mainRequested = true }
    mutating func requestMain(hasOpener: Bool) -> Bool {
        prepareMain()
        opening = true
        pendingOpen = !hasOpener
        return hasOpener
    }
    mutating func registerOpener() -> Bool {
        let shouldOpen = pendingOpen
        pendingOpen = false
        return shouldOpen
    }
    mutating func mainDidAppear() {
        prepareMain()
        mainPresented = true
        pendingOpen = false
        opening = false
    }
    func menuInserted(saved: Bool) -> Bool { !mainPresented || saved }
    func mayRemoveMenu(mainVisible: Bool) -> Bool { mainPresented && mainVisible }
}

/// A separate cold-start scene graph, selected before entering App.main(). Both
/// Window scenes remain available for deliberate recovery, but are neither presented
/// nor restored by the system on launch. They contain no main or mini render tree
/// until explicitly requested; simply hiding a previously rendered window is not lite.
@available(macOS 15, *)
struct LightweightMacApp: App {
    @NSApplicationDelegateAdaptor(LightweightAppDelegate.self) private var appDelegate
    @Environment(\.openWindow) private var openWindow

    var body: some Scene {
        let model = appDelegate.applicationModel
        Window("Weave", id: "main") {
            LightweightMainContent(delegate: appDelegate, model: model)
        }
        .windowStyle(.titleBar)
        .defaultSize(width: 1080, height: 720)
        .defaultLaunchBehavior(.suppressed)
        .restorationBehavior(.disabled)
        .commands {
            CommandGroup(replacing: .newItem) {}
            CommandGroup(after: .appInfo) {
                UpdateAction(model: model)
            }
            CommandGroup(after: .appSettings) {
                Button(L("迷你窗口")) { openWindow(id: "mini") }
                    .keyboardShortcut("m", modifiers: [.command, .shift])
                    .disabled(!appDelegate.mainPresented)
                Button(L("立即上锁")) { model.preferences.lock() }
                    .keyboardShortcut("l", modifiers: [.command, .control])
                    .disabled(!model.preferences.appLock)
            }
        }

        Window("Weave · " + L("迷你窗口"), id: "mini") {
            LightweightMiniContent(delegate: appDelegate, model: model)
        }
        .windowResizability(.contentSize)
        .defaultLaunchBehavior(.suppressed)
        .restorationBehavior(.disabled)

        MenuBarExtra(isInserted: Binding(get: { appDelegate.menuInserted },
                                         set: { appDelegate.setMenuInserted($0) })) {
            LightweightMenuContent(delegate: appDelegate, model: model)
        } label: {
            LightweightMenuLabel(delegate: appDelegate, model: model)
        }
    }
}

// The Scene declarations may outlive their initial App.body evaluation.
// Each lazy view explicitly observes the delegate: a captured initial Bool
// must not leave a restored main window as a placeholder or a restored status
// menu permanently in cold mode. The native main-window witness remains the
// sole authority for allowing the mini scene and removing the cold menu.
@available(macOS 15, *)
private struct LightweightMainContent: View {
    @ObservedObject var delegate: LightweightAppDelegate
    let model: AppModel

    var body: some View {
        if delegate.mainRequested {
            ContentView(model: model)
                .environmentObject(model)
                .environmentObject(model.vault)
                .background(MainPresentationWitness(delegate: delegate))
        } else {
            Button(L("打开 Weave")) { delegate.requestMain() }.padding()
        }
    }
}

@available(macOS 15, *)
private struct LightweightMiniContent: View {
    @ObservedObject var delegate: LightweightAppDelegate
    let model: AppModel
    var body: some View {
        if delegate.mainPresented {
            MiniStatus(model: model)
                .environment(\.layoutDirection, model.preferences.language == .ar ? .rightToLeft : .leftToRight)
        } else {
            Button(L("打开 Weave")) { delegate.requestMain() }.padding()
        }
    }
}

@available(macOS 15, *)
private struct LightweightMenuContent: View {
    @ObservedObject var delegate: LightweightAppDelegate
    let model: AppModel

    var body: some View {
        MenuBarMenu(model: model, lightweight: !delegate.mainPresented,
                    openMain: { delegate.requestMain() })
    }
}

/// Retain no view or NSWindow here. Bootstrap from the actual application delegate,
/// not from a window's onAppear and not from opening the status menu. The original
/// process lifecycle, wake, lock, network and quit implementation is inherited.
@available(macOS 15, *)
@MainActor
final class LightweightAppDelegate: WeaveAppDelegate, ObservableObject {
    override var isColdScene: Bool { true }
    @Published private(set) var presentation = LightweightPresentationState()
    var mainRequested: Bool { presentation.mainRequested }
    var mainPresented: Bool { presentation.mainPresented }
    private var mainOpener: (() -> Void)?
    private var startup: Task<Void, Never>?
    private var sceneChanges: AnyCancellable?
    private static var preparedStartup: LightweightPreparedStartup?

    static func installPreparedStartup(_ startup: LightweightPreparedStartup) {
        preparedStartup = startup
    }

    private(set) lazy var applicationModel: AppModel = {
        let prepared = Self.preparedStartup
        Self.preparedStartup = nil
        let applicationModel: AppModel
        if let prepared {
            applicationModel = AppModel(vault: prepared.vault, preparedOverrideText: prepared.overrideText)
        } else {
            // A missing internal handoff cannot justify an interactive cold read.
            // Retire to the full UI before that ordinary read is ever attempted.
            applicationModel = AppModel()
        }
        model = applicationModel
        Localization.current = applicationModel.preferences.language
        WeavePalette.current = applicationModel.preferences.palette
        // The lazy content views observe the model themselves. Only scene preferences
        // and the published presentation lifecycle can invalidate this outer scene.
        sceneChanges = ScenePreferenceSnapshot.publisher(applicationModel.preferences).dropFirst().sink { [weak self] _ in
            self?.objectWillChange.send()
        }
        return applicationModel
    }()

    override func applicationWillFinishLaunching(_ notification: Notification) {
        // The ordinary delegate configures the Dock before first visible view.
        // Force the already-prepared single model to exist for the cold path too.
        _ = applicationModel
        super.applicationWillFinishLaunching(notification)
    }

    override func applicationDidFinishLaunching(_ notification: Notification) {
        super.applicationDidFinishLaunching(notification)
        let model = applicationModel
        model.preferences.apply()
        startup = Task { [weak self] in
            // Give the native status item a turn before a legitimate keychain request.
            do { try await Task.sleep(for: .milliseconds(300)) } catch { return }
            guard let self, !Task.isCancelled else { return }
            guard !LightweightLaunchPolicy.needsFullInterface(loaded: model.vault.isLoaded,
                    readOnly: model.vault.isReadOnly, hasSubscriptions: !model.subscriptions.isEmpty) else {
                if !self.mainPresented { self.requestMain() }
                return
            }
            // Cold admission already read the vault and override. No interactive
            // library read or automatic update scheduling before recovery is visible.
            model.startAutomaticUpdates()
            if !model.launched { model.openLibrary() }
        }
    }

    func prepareMain() {
        if !presentation.mainRequested { presentation.prepareMain() }
    }
    func mainDidAppear() {
        if !presentation.mainPresented || presentation.opening { presentation.mainDidAppear() }
        WindowPresence.shared.stay()
        // Called only by the attached, natively visible main-window witness.
        // In particular an absent prepared handoff cannot trigger a library or
        // auto-update/backup read from a merely constructed SwiftUI view.
        let model = applicationModel
        if !model.vault.isLoaded || !model.launched { model.openLibrary() }
        model.startAutomaticUpdates()
    }

    /// Keep a reachable, ordinary menu action until the main UI actually appears,
    /// including if the system tries to remove the item or the vault cannot open.
    var menuInserted: Bool { presentation.menuInserted(saved: applicationModel.preferences.menuBar) }
    func setMenuInserted(_ value: Bool) {
        let mainVisible = LightweightMainVisibility.isVisible
        if !value && !presentation.mayRemoveMenu(mainVisible: mainVisible) {
            // SwiftUI may write the same binding value repeatedly while updating the menu.
            if !presentation.opening { requestMain() }
            return
        }
        applicationModel.preferences.setMenuBar(value)
    }

    func registerMainOpener(_ open: @escaping () -> Void) {
        mainOpener = open
        WindowPresence.shared.openWith { [weak self] in
            guard let self else { return }
            self.prepareMain()
            open()
        }
        if presentation.pendingOpen && presentation.registerOpener() { WindowPresence.shared.open() }
    }

    func requestMain() {
        if presentation.requestMain(hasOpener: mainOpener != nil) {
            // Use the existing close/reopen policy: Dock restores before the
            // main scene is requested, and activation occurs on its next turn.
            WindowPresence.shared.open()
        }
    }

    // Apple documents defaultLaunchBehavior for Dock reopens as well as startup.
    // Use the same explicit open action rather than relying on suppressed scenes.
    override func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        requestMain()
        return false
    }

    override func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        startup?.cancel()
        return super.applicationShouldTerminate(sender)
    }
}

/// Native window witness, not the creation or onAppear of an arbitrary SwiftUI view.
@available(macOS 15, *)
private struct MainPresentationWitness: NSViewRepresentable {
    let delegate: LightweightAppDelegate

    final class Probe: NSView {
        weak var delegate: LightweightAppDelegate?
        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            let center = NotificationCenter.default
            center.removeObserver(self)
            guard let window else { return }
            for event in [NSWindow.didBecomeKeyNotification, NSWindow.didChangeOcclusionStateNotification] {
                center.addObserver(self, selector: #selector(check), name: event, object: window)
            }
            check()
        }
        @objc func check() {
            // publish after the view update that attached this native witness.
            Task { @MainActor [weak self] in
                guard let self, let window = self.window, window.isVisible, !window.isMiniaturized,
                      window.occlusionState.contains(.visible) else { return }
                self.delegate?.mainDidAppear()
            }
        }
    }

    func makeNSView(context: Context) -> Probe {
        let view = Probe()
        view.delegate = delegate
        return view
    }
    func updateNSView(_ view: Probe, context: Context) {}
    static func dismantleNSView(_ view: Probe, coordinator: ()) {
        NotificationCenter.default.removeObserver(view)
    }
}

@available(macOS 15, *)
private struct LightweightMenuLabel: View {
    @ObservedObject var delegate: LightweightAppDelegate
    let model: AppModel
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        MenuBarStatusLabel(model: model, exit: model.core.live.exit, registerOrdinaryOpener: false)
            .onAppear {
                // Register the scene-context action for a Dock/recovery event. An
                // ordinary accessible "Open Weave" menu item is independently present.
                let open = openWindow
                Task { @MainActor in
                    delegate.registerMainOpener { open(id: "main") }
                }
            }
    }
}
