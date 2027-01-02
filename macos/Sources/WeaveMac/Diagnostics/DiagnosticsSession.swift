import Foundation
import WeaveImport

/// What the check page found. It belongs to the window rather than to the page, so looking at another
/// tab or page for a while does not throw the answers away.
@MainActor
final class DiagnosticsSession: ObservableObject {
    @Published var tab = DiagnosticsView.Tab.check
    let network = NetworkCheckRun()
    let tools = LineToolsRun()
}

@MainActor
final class NetworkCheckRun: ObservableObject {
    typealias Lookup = @Sendable () async -> (exit: NetworkCheck.Exit, names: Bool?)
    typealias Probe = @Sendable (NetworkCheck.Site) async -> NetworkCheck.SiteResult

    @Published private(set) var running = false
    /// Checking again, with nothing new to show yet.
    @Published private(set) var waiting = false
    @Published private(set) var exit: NetworkCheck.Exit?
    @Published private(set) var names: Bool?
    @Published private(set) var sites: [String: NetworkCheck.SiteResult]
    /// The route the shown results were measured on.
    private(set) var measured = MacConnectionState.stopped
    private let lookup: Lookup
    private let probe: Probe
    private var task: Task<Void, Never>?

    init(exit: NetworkCheck.Exit? = nil, names: Bool? = nil, sites: [String: NetworkCheck.SiteResult] = [:],
         lookup: @escaping Lookup = {
             async let found = NetworkCheck().exit()
             async let resolved = NetworkCheck.resolvesThroughWeave()
             return await (found, resolved)
         },
         probe: @escaping Probe = { await NetworkCheck().probe($0) }) {
        self.exit = exit
        self.names = names
        self.sites = sites
        self.lookup = lookup
        self.probe = probe
    }

    deinit { task?.cancel() }

    /// The last answers stay on screen until the new ones arrive.
    func start(on state: MacConnectionState) {
        stop()
        running = true
        waiting = true
        measured = state
        task = Task { [weak self, lookup, probe] in
            let found = await lookup()
            guard !Task.isCancelled, let self else { return }
            self.names = found.names
            self.exit = found.exit
            self.sites = [:]
            self.waiting = false
            await withTaskGroup(of: (String, NetworkCheck.SiteResult).self) { group in
                for site in NetworkCheck.sites { group.addTask { (site.id, await probe(site)) } }
                for await (id, value) in group where !Task.isCancelled { self.sites[id] = value }
            }
            guard !Task.isCancelled else { return }
            self.running = false
        }
    }

    func stop() {
        task?.cancel()
        task = nil
        if running { running = false }
        if waiting { waiting = false }
    }

    /// Answers from another route say nothing about this one.
    func routeChanged(to state: MacConnectionState) {
        guard state != measured else { return }
        stop()
        measured = state
        guard exit != nil || names != nil || !sites.isEmpty else { return }
        exit = nil
        names = nil
        sites = [:]
    }
}

@MainActor
final class LineToolsRun: ObservableObject {
    enum Kind { case speed, line, nat, certificate, trace }

    @Published private(set) var running: Kind?
    @Published private(set) var download: Double?
    @Published private(set) var upload: Double?
    @Published private(set) var line: LatencySummary?
    @Published private(set) var nat: LineTools.NATResult?
    @Published private(set) var certificate: LineTools.Certificate?
    @Published private(set) var hops: [String] = []
    @Published private(set) var problem = ""
    @Published var host = ""
    private var task: Task<Void, Never>?

    deinit { task?.cancel() }

    func stop() {
        task?.cancel()
        task = nil
        if running != nil { running = nil }
    }

    private func start(_ kind: Kind, _ work: @escaping @MainActor () async throws -> Void) {
        stop()
        running = kind
        problem = ""
        task = Task {
            do { try await work() }
            catch {
                if !Task.isCancelled { problem = describe(error) }
            }
            if !Task.isCancelled { running = nil }
        }
    }

    func speed() {
        download = nil
        upload = nil
        start(.speed) { [self] in
            download = try await LineTools.speed(upload: false) { self.download = $0 }
            try Task.checkCancellation()
            upload = try await LineTools.speed(upload: true) { self.upload = $0 }
        }
    }

    func measureLine() {
        line = nil
        start(.line) { [self] in line = await LineTools.line { self.line = $0 } }
    }

    func detectNAT() {
        nat = nil
        start(.nat) { [self] in nat = await LineTools.nat() }
    }

    func inspect() {
        certificate = nil
        hops = []
        start(.certificate) { [self] in certificate = try await LineTools.certificate(host: host) }
    }

    func trace() {
        certificate = nil
        hops = []
        start(.trace) { [self] in try await LineTools.trace(host: host) { self.hops.append($0) } }
    }
}
