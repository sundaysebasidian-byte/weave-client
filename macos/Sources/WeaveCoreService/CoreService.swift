import Darwin
import Foundation
import WeaveCoreBroker
import WeaveCoreRuntime

protocol ServiceCoreChild: Sendable {
    var processIdentifier: Int32 { get }
    var isRunning: Bool { get }
    func waitForExit(timeout: Duration) async throws -> Int32
    func stop() async -> Bool
}
extension CoreProcess: ServiceCoreChild {}

typealias ServiceCoreFactory = @Sendable (MacRuntime, CoreProcess.Mode, @escaping @Sendable () -> Void) throws -> any ServiceCoreChild

/// Owns one core across all authenticated connections to this service instance.
/// Root execution requires a sealed production installation capability; arbitrary
/// executable paths and injected factories remain restricted to ordinary processes.
package final class CoreService: Sendable {
    private let ownership = ServiceOwnership()
    private let root: URL
    private let enableTun: Bool
    private let factory: ServiceCoreFactory
    private let dns: (any SystemDNSControlling)?
    private let geodata: URL?
    private let blocker: (any TunnelBlocking)?

    package convenience init(executable: URL, runtimeRoot: URL, enableTun: Bool) throws {
        try self.init(runtimeRoot: runtimeRoot, enableTun: enableTun) { runtime, mode, onExit in
            try CoreProcess(executable: executable, runtime: runtime, mode: mode, environment: .isolated, onExit: onExit)
        }
    }

    package convenience init(installation: ManagedCoreInstallation, enableTun: Bool,
                             dns: (any SystemDNSControlling)? = nil, blocker: (any TunnelBlocking)? = nil) throws {
        try installation.validateExecutionAuthority()
        // Part of the verified snapshot, so the signature covers it.
        let geodata = installation.coreURL.deletingLastPathComponent().appendingPathComponent("geodata", isDirectory: true)
        self.init(validatedRoot: installation.runtimeRoot, enableTun: enableTun, dns: dns, blocker: blocker,
                  geodata: FileManager.default.fileExists(atPath: geodata.path) ? geodata : nil, factory: { runtime, mode, onExit in
            var inherited = runtime
            inherited.additionalInheritedLeases.append(installation.lease)
            return try CoreProcess(executable: installation.coreURL, runtime: inherited, mode: mode,
                                   environment: .isolated, onExit: onExit)
        })
    }

    convenience init(runtimeRoot: URL, enableTun: Bool, dns: (any SystemDNSControlling)? = nil,
                     blocker: (any TunnelBlocking)? = nil, factory: @escaping ServiceCoreFactory) throws {
        guard geteuid() != 0 else { throw BrokerFailure.unauthorized }
        self.init(validatedRoot: runtimeRoot, enableTun: enableTun, dns: dns, blocker: blocker, factory: factory)
    }

    private init(validatedRoot: URL, enableTun: Bool, dns: (any SystemDNSControlling)?,
                 blocker: (any TunnelBlocking)?, geodata: URL? = nil, factory: @escaping ServiceCoreFactory) {
        self.blocker = blocker
        self.geodata = geodata
        root = validatedRoot
        self.enableTun = enableTun
        self.dns = dns
        self.factory = factory
    }

    package func session(for peer: BrokerPeer) -> any BrokerSession {
        makeSession(for: peer)
    }

    func makeSession(for peer: BrokerPeer) -> CoreServiceSession {
        CoreServiceSession(peer: peer, ownership: ownership, root: root, enableTun: enableTun, dns: dns,
                           blocker: blocker, geodata: geodata, factory: factory)
    }

    /// A failed shutdown keeps the owner reachable so the host can retry rather than
    /// deallocating a still-live child or permitting another connection to acquire it.
    package func shutdown() async -> Bool { await ownership.shutdown() }
}

private actor ServiceOwnership {
    private var closed = false
    private var owner: CoreServiceSession?
    private var lastLeaseRelease: ContinuousClock.Instant?

    func acquire(_ session: CoreServiceSession) throws -> Bool {
        guard !closed else { throw BrokerFailure.unavailable }
        guard owner == nil else { throw BrokerFailure.busy }
        owner = session
        return lastLeaseRelease.map { $0.duration(to: .now) < .seconds(1) } ?? false
    }

    func release(_ id: UUID, closedLease: Bool) {
        guard owner?.id == id else { return }
        owner = nil
        if closedLease { lastLeaseRelease = .now }
    }

    func shutdown() async -> Bool {
        closed = true
        return await owner?.shutdown() ?? true
    }
}

actor CoreServiceSession: BrokerSession {
    nonisolated let id = UUID()
    private let peer: BrokerPeer
    private let ownership: ServiceOwnership
    private let root: URL
    private let enableTun: Bool
    private let factory: ServiceCoreFactory
    private let dns: (any SystemDNSControlling)?
    private let geodata: URL?
    private let blocker: (any TunnelBlocking)?
    private var ownsDNS = false
    private var state: BrokerState = .stopped
    private var desiredState: BrokerState = .stopped
    private var closed = false
    private var ownsSlot = false
    private var machineLease: ServiceMachineLease?
    private var startup: (id: UUID, task: Task<BrokerReply, Never>)?
    private var shutdownTask: (id: UUID, task: Task<Bool, Never>)?
    private var launchID: UUID?
    private(set) var runtime: MacRuntime?
    private(set) var child: (any ServiceCoreChild)?
    /// What the running core was last given.
    private var active: RoutingPlan?
    private var reloading: Task<BrokerReply, Never>?
    private let quality = ExitQuality()

    fileprivate init(peer: BrokerPeer, ownership: ServiceOwnership, root: URL, enableTun: Bool,
                     dns: (any SystemDNSControlling)?, blocker: (any TunnelBlocking)?, geodata: URL?,
                     factory: @escaping ServiceCoreFactory) {
        self.blocker = blocker
        self.geodata = geodata
        self.peer = peer
        self.ownership = ownership
        self.root = root
        self.enableTun = enableTun
        self.dns = dns
        self.factory = factory
    }

    func handle(_ request: BrokerRequest) async -> BrokerReply {
        guard !closed else { return .failure(.unavailable) }
        guard peer.userID != 0, peer.userID != uid_t.max, peer.processID > 0 else { return .failure(.unauthorized) }
        guard (try? BrokerMessage.encode(request)) != nil else { return .failure(.invalidRequest) }
        switch request {
        case let .start(provider, node, plan):
            guard startup == nil, shutdownTask == nil, runtime == nil, child == nil else { return .failure(.busy) }
            guard !Task.isCancelled else { return .failure(.unavailable) }
            desiredState = .running
            state = .starting
            let operation = UUID()
            let task = Task { await start(provider: provider, node: node, plan: plan) }
            startup = (operation, task)
            let result = await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
            if startup?.id == operation { startup = nil }
            return result
        case let .reload(provider, node, plan):
            guard state == .running, reloading == nil, let runtime, let active, let operation = launchID,
                  child?.isRunning == true else { return .failure(reloading == nil ? .unavailable : .busy) }
            guard plan.canReplace(active) else { return .failure(.invalidRequest) }
            let task = Task { await reload(runtime, provider: provider, node: node, plan: plan, operation: operation) }
            reloading = task
            defer { reloading = nil }
            return await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
        case .stop:
            desiredState = .stopped
            return await stop() ? .state(.stopped, mixedPort: nil) : .failure(.stopFailed)
        case .status:
            if state == .running, child?.isRunning != true {
                desiredState = .failed
                _ = await stop()
            }
            return .state(state, mixedPort: state == .running ? runtime?.mixedPort : nil)
        case let .resolve(host):
            guard state == .running, let runtime, let child, child.isRunning, let operation = launchID else { return .failure(.unavailable) }
            do {
                let addresses = try await CoreDNSResolver(controllerPort: runtime.controllerPort, secret: runtime.secret,
                                                         processID: child.processIdentifier).resolve(host)
                guard !closed, state == .running, launchID == operation, child.isRunning else { return .failure(.unavailable) }
                let result = BrokerReply.addresses(addresses)
                guard (try? BrokerMessage.encode(result)) != nil else { return .failure(.dnsFailed) }
                return result
            } catch { return .failure(.dnsFailed) }
        case .traffic:
            guard state == .running, let runtime, child?.isRunning == true else { return .failure(.unavailable) }
            guard let reading = try? await CoreTelemetry(runtime: runtime).traffic() else { return .failure(.unavailable) }
            return .traffic(reading)
        case .latency:
            guard state == .running, let runtime, child?.isRunning == true else { return .failure(.unavailable) }
            return .latency(milliseconds: await CoreTelemetry(runtime: runtime).latency())
        case .connections, .snapshot:
            guard state == .running, let runtime, child?.isRunning == true,
                  let sample = try? await CoreTelemetry(runtime: runtime).snapshot() else { return .failure(.unavailable) }
            var list = sample.connections
            while true {
                let reply: BrokerReply
                if request == .snapshot {
                    guard let up = sample.upload, let down = sample.download else { return .failure(.unavailable) }
                    reply = .snapshot(list, upload: up, download: down)
                } else { reply = .connections(list) }
                if (try? BrokerMessage.encode(reply)) != nil { return reply }
                guard !list.isEmpty else { return .failure(.unavailable) }
                list.removeLast((list.count + 1) / 2)
            }
        case let .closeConnection(id):
            guard state == .running, let runtime, child?.isRunning == true,
                  (try? await CoreTelemetry(runtime: runtime).close(connection: id)) != nil else { return .failure(.unavailable) }
            return .done
        case let .probe(proxy):
            guard state == .running, let runtime, child?.isRunning == true else { return .failure(.unavailable) }
            return .latency(milliseconds: await CoreTelemetry(runtime: runtime).latency(of: proxy))
        case .unblock:
            do { try blocker?.release() } catch { return .failure(.blockFailed) }
            return .done
        case .blocking:
            blocker?.reassert()
            return .blocking(blocker?.isEngaged == true)
        }
    }

    func close() async { _ = await shutdown() }

    func shutdown() async -> Bool {
        closed = true
        desiredState = .stopped
        return await stop()
    }

    private func start(provider: String, node: String?, plan: RoutingPlan) async -> BrokerReply {
        var failure = BrokerFailure.startFailed
        // A block that was already there outlives a failed reconnect.
        var engagedNow = false
        do {
            try Task.checkCancellation()
            let handoff = try await ownership.acquire(self)
            ownsSlot = true
            let acquiredLease = try await ServiceMachineLease.acquire(root: root, handoff: handoff)
            machineLease = acquiredLease
            try Task.checkCancellation()
            let root = root, enableTun = enableTun, geodata = geodata
            let prepared = await Task.detached {
                Result {
                    try CoreRuntime.prepare(provider: provider, selectedNodeName: node, plan: plan, geodata: geodata,
                                            enableTun: enableTun, root: root)
                }
            }.value
            do {
                runtime = try prepared.get()
                runtime?.additionalInheritedLeases = [acquiredLease.handle]
            } catch let error as BrokerFailure { throw error }
            catch { throw BrokerFailure.invalidProfile }
            try Task.checkCancellation()
            guard let runtime else { throw BrokerFailure.startFailed }
            let checker = try factory(runtime, .checkConfiguration, {})
            child = checker
            let result = try await checker.waitForExit(timeout: .seconds(10))
            guard !checker.isRunning else { throw BrokerFailure.startFailed }
            child = nil
            guard result == 0 else { throw BrokerFailure.invalidProfile }
            try Task.checkCancellation()
            if let blocker {
                do {
                    if plan.killSwitch {
                        engagedNow = !blocker.isEngaged
                        try blocker.engage(tunnel: runtime.tunDevice, excluding: plan.tunExclusions)
                    } else {
                        try blocker.release()
                    }
                } catch { throw BrokerFailure.blockFailed }
            }
            let operation = UUID()
            launchID = operation
            let process = try factory(runtime, .run) { [weak self] in
                Task { await self?.childExited(operation) }
            }
            child = process
            try await CoreRuntime.waitUntilReady(runtime: runtime, pid: process.processIdentifier, requireTun: enableTun,
                                                  tunExclusions: plan.tunExclusions)
            try Task.checkCancellation()
            if let dns {
                ownsDNS = true
                try dns.takeOver()
                try Task.checkCancellation()
            }
            guard !closed, desiredState == .running, launchID == operation, process.isRunning else { throw BrokerFailure.startFailed }
            active = plan
            state = .running
            await quality.follow(runtime)
            return .state(.running, mixedPort: runtime.mixedPort)
        } catch let error as BrokerFailure { failure = error }
        catch is CancellationError { failure = desiredState == .failed ? .startFailed : .unavailable }
        catch { failure = .startFailed }
        if desiredState == .running { desiredState = .failed }
        if engagedNow { try? blocker?.release() }
        if !(await cleanUp()) { failure = .stopFailed }
        return .failure(failure)
    }

    /// A refused configuration leaves the core with the one it has.
    private func reload(_ runtime: MacRuntime, provider: String, node: String?, plan: RoutingPlan, operation: UUID) async -> BrokerReply {
        do {
            let next = try await CoreRuntime.reload(runtime, provider: provider, selectedNodeName: node, plan: plan,
                                                    geodata: geodata, enableTun: enableTun)
            guard !Task.isCancelled, launchID == operation, state == .running else { return .failure(.unavailable) }
            self.runtime = next
            active = plan
            await quality.follow(next)
            return .state(.running, mixedPort: next.mixedPort)
        } catch is CancellationError { return .failure(.unavailable) }
        catch { return .failure(Task.isCancelled ? .unavailable : .invalidProfile) }
    }

    private func childExited(_ operation: UUID) async {
        guard launchID == operation, desiredState == .running else { return }
        desiredState = .failed
        _ = await stop()
    }

    private func stop() async -> Bool {
        let operation: (id: UUID, task: Task<Bool, Never>)
        if let shutdownTask {
            operation = shutdownTask
        } else {
            state = .stopping
            startup?.task.cancel()
            reloading?.cancel()
            let starting = startup, pending = reloading
            // Start cleans its own failed resources and never waits on this task.
            let task = Task {
                if let starting {
                    _ = await starting.task.value
                    // Another waiter can resume before the original start caller.
                    if startup?.id == starting.id { startup = nil }
                }
                // It may still be writing into the session's directory.
                _ = await pending?.value
                return await cleanUp()
            }
            operation = (UUID(), task)
            shutdownTask = operation
        }
        let result = await operation.task.value
        // Every waiter retires the completed operation before replying. A later
        // waiter must not clear a new stop that began after another waiter resumed.
        if shutdownTask?.id == operation.id { shutdownTask = nil }
        return result
    }

    private func cleanUp() async -> Bool {
        launchID = nil
        active = nil
        await quality.stop()
        // Before the tunnel goes. A failed restore keeps its record for the next start.
        if ownsDNS {
            try? dns?.restore()
            ownsDNS = false
        }
        if let child {
            guard await child.stop(), !child.isRunning else { state = .failed; return false }
            self.child = nil
        }
        if let runtime {
            guard (try? runtime.directory.removeAfterCoreExit()) == true else { state = .failed; return false }
            self.runtime = nil
        }
        let hadLease = machineLease != nil
        do { try machineLease?.close() } catch { state = .failed; return false }
        machineLease = nil
        if ownsSlot {
            await ownership.release(id, closedLease: hadLease)
            ownsSlot = false
        }
        state = desiredState == .running ? .failed : desiredState
        return true
    }
}
