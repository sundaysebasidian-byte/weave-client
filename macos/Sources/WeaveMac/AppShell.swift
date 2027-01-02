import AppKit
import Combine
import SwiftUI

/// The app runs on AppKit alone while only its menu bar item shows. SwiftUI draws the inside of a
/// window, and a closed window takes its whole view tree with it.
@main
enum WeaveEntryPoint {
    @MainActor static func main() {
        let prepared = autoreleasepool {
            LightweightLaunchPolicy.useColdStartup(defaults: .standard) ? LightweightPreparedStartup.prepare() : nil
        }
        let delegate = WeaveAppDelegate(prepared: prepared)
        NSApplication.shared.delegate = delegate
        withExtendedLifetime(delegate) { NSApplication.shared.run() }
    }
}

/// Where the main window is. Kept outside the window, so closing it does not forget the page.
@MainActor
final class AppNavigation: ObservableObject {
    @Published var destination = MacDestination.connection
    @Published var settingsTab = SettingsView.Tab.general

    func openSettings(_ tab: SettingsView.Tab) {
        settingsTab = tab
        destination = .settings
    }
}

/// Never smaller than its pages need. From macOS 26 on a hosting view that is told not to measure its
/// content clears the limit of the window it is put into.
final class MainWindow: NSWindow {
    static let smallest = NSSize(width: 900, height: 620)

    override var contentMinSize: NSSize {
        get { super.contentMinSize }
        set { super.contentMinSize = Self.smallest }
    }
}

/// Makes the two windows when they are asked for and lets go of them when they close.
@MainActor
final class AppWindows: NSObject, NSWindowDelegate {
    private let model: AppModel
    private let presence: WindowPresence
    let navigation = AppNavigation()
    private(set) var main: NSWindow?
    private(set) var mini: NSWindow?

    init(model: AppModel, presence: WindowPresence = .shared) {
        self.model = model
        self.presence = presence
    }

    func openMain() {
        if let main {
            if main.isMiniaturized { main.deminiaturize(nil) }
            main.makeKeyAndOrderFront(nil)
            return
        }
        let host = NSHostingView(rootView: ContentView(model: model, navigation: navigation, presence: presence)
            .environmentObject(model).environmentObject(model.vault))
        // The window has limits of its own; measuring every page for them is work on each change.
        host.sizingOptions = []
        let window = MainWindow(contentRect: NSRect(x: 0, y: 0, width: 1080, height: 720),
                                styleMask: [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView],
                                backing: .buffered, defer: true)
        window.title = "Weave"
        WeaveWindowChrome.style(window)
        window.contentView = host
        window.contentMinSize = MainWindow.smallest
        show(window, savedAs: "main")
        main = window
    }

    func openMini() {
        if let mini {
            mini.makeKeyAndOrderFront(nil)
            return
        }
        let controller = NSHostingController(rootView: MiniWindowContent(model: model))
        controller.sizingOptions = .preferredContentSize
        let window = NSWindow(contentViewController: controller)
        window.styleMask = [.titled, .closable, .miniaturizable]
        window.title = "Weave · " + L("迷你窗口")
        show(window, savedAs: "mini")
        mini = window
    }

    private func show(_ window: NSWindow, savedAs name: String) {
        window.isReleasedWhenClosed = false
        window.isRestorable = false
        window.tabbingMode = .disallowed
        window.delegate = self
        if !window.setFrameUsingName(name) { window.center() }
        window.setFrameAutosaveName(name)
        window.makeKeyAndOrderFront(nil)
    }

    func windowWillClose(_ notification: Notification) {
        guard let window = notification.object as? NSWindow else { return }
        if window === main { main = nil } else if window === mini { mini = nil } else { return }
        // Free the name at once, as the next window can come before this one is gone.
        window.setFrameAutosaveName("")
        // After the click or key that closed it has run its course.
        DispatchQueue.main.async {
            window.contentViewController = nil
            window.contentView = nil
            window.delegate = nil
        }
    }
}

private struct MiniWindowContent: View {
    @ObservedObject var model: AppModel

    var body: some View {
        MiniStatus(model: model)
            .environment(\.layoutDirection, model.preferences.language == .ar ? .rightToLeft : .leftToRight)
            .environment(\.locale, Locale(identifier: model.preferences.language.rawValue))
    }
}

/// Keeps the signal from ending the app on the spot. Runs on any thread, so it does nothing else.
private func heard(_ signal: Int32) {}

@MainActor
final class WeaveAppDelegate: NSObject, NSApplicationDelegate {
    private let model: AppModel
    private let windows: AppWindows
    /// Everything was read without asking, so the app starts with the menu bar item alone.
    private let startsClosed: Bool
    private let presence = WindowPresence.shared
    private var status: StatusItemController?
    private var menus: MainMenu?
    private var startup: Task<Void, Never>?
    private var terminating = false
    private var endRequests: DispatchSourceSignal?

    init(prepared: LightweightPreparedStartup? = nil) {
        if let prepared { model = AppModel(vault: prepared.vault, preparedOverrideText: prepared.overrideText) }
        else { model = AppModel() }
        startsClosed = prepared != nil
        windows = AppWindows(model: model)
        // Before anything is drawn, so it starts in the chosen language and colours.
        Localization.current = model.preferences.language
        WeavePalette.current = model.preferences.palette
        super.init()
    }

    func applicationWillFinishLaunching(_ notification: Notification) {
        let preferences = model.preferences
        menus = MainMenu(model: model, windows: windows, presence: presence)
        presence.openWith { [weak windows] in windows?.openMain() }
        if startsClosed { presence.startClosed() }
        presence.manageDock(startingInMenu: !startsClosed && preferences.canStartInMenu && !preferences.lightweightStartup) { [weak preferences] in
            preferences?.menuBar == true
        }
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        model.preferences.apply()
        status = StatusItemController(model: model, windows: windows, presence: presence)
        for name in [NSWorkspace.screensDidSleepNotification, NSWorkspace.sessionDidResignActiveNotification] {
            NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(lock), name: name, object: nil)
        }
        NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(didWake), name: NSWorkspace.didWakeNotification, object: nil)
        quitWhenTold()
        if !startsClosed { windows.openMain() }
        startup = Task { [weak self] in await self?.openLibrary() }
    }

    /// Ended by another program, Weave still puts the system proxy back first; otherwise the Mac would be
    /// left without a network. A handler, unlike ignoring the signal, is not passed on to the core.
    private func quitWhenTold() {
        signal(SIGTERM, heard)
        let source = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
        source.setEventHandler { MainActor.assumeIsolated { NSApplication.shared.terminate(nil) } }
        source.resume()
        endRequests = source
    }

    private func openLibrary() async {
        // Long enough for the window to draw before the keychain can block it.
        do { try await Task.sleep(for: .milliseconds(300)) } catch { return }
        let preferences = model.preferences
        model.startAutomaticUpdates()
        model.openLibrary()
        let healthy = !LightweightLaunchPolicy.needsFullInterface(
            loaded: model.vault.isLoaded, readOnly: model.vault.isReadOnly, hasSubscriptions: !model.subscriptions.isEmpty)
        guard !startsClosed else {
            if !healthy { presence.open() }
            return
        }
        preferences.qualifyLightweightStartup(healthyLibrary: healthy)
        guard presence.startingInMenu, healthy, preferences.canStartInMenu, let window = windows.main,
              window.attachedSheet == nil, !window.styleMask.contains(.fullScreen) else {
            presence.stay()
            return
        }
        window.performClose(nil)
    }

    @objc private func didWake() { model.wokeUp() }

    func applicationDidHide(_ notification: Notification) { lock() }

    @objc private func lock() { model.preferences.lock() }

    /// Starting Weave again while it runs in the background, or a click on its Dock icon.
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        presence.open()
        return false
    }

    /// Without a menu bar item there would be no way back to a closed window.
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { !model.preferences.menuBar }

    func applicationSupportsSecureRestorableState(_ app: NSApplication) -> Bool { true }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        guard !terminating else { return .terminateLater }
        terminating = true
        startup?.cancel()
        Task {
            await model.shutdown()
            sender.reply(toApplicationShouldTerminate: true)
        }
        return .terminateLater
    }
}
