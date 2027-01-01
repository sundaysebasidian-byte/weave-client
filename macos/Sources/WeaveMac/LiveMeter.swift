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

/// Whether anyone can see the main window. Drawing stops while it is covered or minimised, and a
/// closed window gives its pages back.
@MainActor
final class WindowPresence: ObservableObject {
    static let shared = WindowPresence()
    weak var mainWindow: NSWindow?
    @Published private(set) var visible = true
    @Published private(set) var closed = false

    func shown(_ value: Bool) {
        if value, closed { closed = false }
        if visible != value { visible = value }
    }

    func close() {
        guard !closed || visible else { return }
        visible = false
        closed = true
        MonetArt.release()
        // Once the pages are gone.
        Task {
            try? await Task.sleep(for: .seconds(1))
            Self.returnFreedMemory()
        }
    }

    /// The allocator keeps what a large parse or a closed window freed until it is asked.
    nonisolated static func returnFreedMemory() { malloc_zone_pressure_relief(nil, 0) }
}
