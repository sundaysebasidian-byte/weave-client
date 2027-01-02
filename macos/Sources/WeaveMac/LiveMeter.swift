import AppKit
import Foundation
import WeaveCoreBroker

/// Throughput and delay, which change every second while connected. Apart from the controller, so
/// that only the views showing them are drawn again, and only while someone can see them.
@MainActor
final class LiveMeter: ObservableObject {
    enum Watcher { case home, menu, mini }

    // The headline and the ink only care whether the exit responds. They
    // must not invalidate the node list, menu and controls on every tick.
    @MainActor final class ExitStatus: ObservableObject {
        @Published var latency: ExitLatency = .unknown
    }

    let exit = ExitStatus()
    private(set) var reading = LiveReading()
    private var watchers: Set<Watcher> = []
    var onWatched: () -> Void = {}

    var watched: Bool { !watchers.isEmpty }

    func watch(_ watcher: Watcher, _ watching: Bool) {
        guard watchers.contains(watcher) != watching else { return }
        if watching {
            // The view was left behind while nobody looked.
            objectWillChange.send()
            watchers.insert(watcher)
            onWatched()
        } else {
            watchers.remove(watcher)
        }
    }

    func update(_ change: (inout LiveReading) -> Void) {
        var next = reading
        change(&next)
        guard next != reading else { return }
        if watched && next.changesDisplay(from: reading) { objectWillChange.send() }
        reading = next
        if exit.latency != next.latency { exit.latency = next.latency }
    }
}

/// The running connections, for the one page that lists them.
@MainActor
final class ConnectionFeed: ObservableObject {
    @Published private(set) var connections: [CoreConnection] = []

    func show(_ value: [CoreConnection]) { if value != connections { connections = value } }
}

/// Whether anyone can see the main window. Drawing stops while it is covered or minimised. A closed
/// window gives its pages back and takes the Dock icon with it; the menu bar item brings both back.
@MainActor
final class WindowPresence: ObservableObject {
    static let shared = WindowPresence()
    weak var mainWindow: NSWindow?
    @Published private(set) var visible = true
    @Published private(set) var closed = false
    /// Opening straight to the menu bar: the Dock stays out of it until the window is meant to stay.
    private(set) var startingInMenu = false
    /// Whether the menu bar item is there to open the window again. Nil outside the app.
    private var menuBarShown: (() -> Bool)?
    /// SwiftUI's own way to open the main window.
    private var opener: (() -> Void)?

    func shown(_ value: Bool) {
        if value, closed {
            closed = false
            updateDock()
        }
        if visible != value { visible = value }
    }

    func close() {
        visible = false
        closed = true
        startingInMenu = false
        MonetArt.release()
        Task {
            // The window is still on its way out while it says that it closes.
            updateDock()
            // Once the pages are gone.
            try? await Task.sleep(for: .seconds(1))
            Self.returnFreedMemory()
        }
    }

    /// The allocator keeps what a large parse or a closed window freed until it is asked. From macOS 26 on it
    /// cannot be asked; there MallocSpaceEfficient in Info.plist has it give memory back by itself.
    nonisolated static func returnFreedMemory() { malloc_zone_pressure_relief(nil, 0) }

    // MARK: Dock

    func manageDock(startingInMenu: Bool, menuBarShown: @escaping () -> Bool) {
        self.startingInMenu = startingInMenu
        self.menuBarShown = menuBarShown
        updateDock()
    }

    func openWith(_ opener: @escaping () -> Void) { self.opener = opener }

    /// The window stays after all, such as when the library could not be opened.
    func stay() {
        guard startingInMenu else { return }
        startingInMenu = false
        updateDock()
    }

    /// Brings the main window back, whether it was closed, minimised or behind other apps.
    func open() {
        startingInMenu = false
        // First, so that the pages are there before the window is.
        if closed { closed = false }
        updateDock()
        if let window = mainWindow, window.isMiniaturized { window.deminiaturize(nil) }
        opener?()
        // An app that has just come back to the Dock gets its menus on the next turn.
        DispatchQueue.main.async { NSApplication.shared.activate(ignoringOtherApps: true) }
    }

    nonisolated static func policy(closed: Bool, startingInMenu: Bool, menuBar: Bool) -> NSApplication.ActivationPolicy {
        menuBar && (closed || startingInMenu) ? .accessory : .regular
    }

    /// Without the menu bar item the Dock is the only way back, so the icon stays.
    func updateDock() {
        guard let menuBarShown else { return }
        let policy = Self.policy(closed: closed, startingInMenu: startingInMenu, menuBar: menuBarShown())
        if NSApplication.shared.activationPolicy() != policy { NSApplication.shared.setActivationPolicy(policy) }
    }
}
