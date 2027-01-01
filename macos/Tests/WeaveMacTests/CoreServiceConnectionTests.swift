import CryptoKit
import Foundation
import Testing
import WeaveCoreBroker
import WeaveCoreRuntime
@testable import WeaveMac

@Suite("GUI TUN service integration", .serialized) @MainActor
struct CoreServiceConnectionTests {
    @Test func unsignedAppCannotRegisterOrSendProvider() async throws {
        let registration = Registration()
        let manager = CoreServiceManager(registration: registration, validateIdentity: { throw BrokerFailure.unauthorized })
        await manager.enable()
        #expect(registration.registerCount == 0)
        #expect(throws: (any Error).self) { try manager.requireEnabled() }
        let fixture = Fixture(manager: manager)
        fixture.start()
        #expect(fixture.controller.state == .failed)
        #expect(fixture.channel.requests.isEmpty)
        #expect(!fixture.controller.hasOwnedSession)
    }

    @Test func serviceMustMatchTheRunningAppBeforeConnecting() async throws {
        let registration = Registration()
        let manager = CoreServiceManager(registration: registration, validateIdentity: {})
        #expect(throws: (any Error).self) { try manager.requireEnabled() }
        registration.refusal = CoreServiceInstallation.Failure.cancelled
        await manager.enable()
        #expect(manager.status == .notInstalled)
        #expect(manager.message.contains("已取消授权"))
        registration.refusal = nil
        await manager.enable()
        try manager.requireEnabled()
        registration.status = .outdated
        #expect(throws: (any Error).self) { try manager.requireEnabled() }
        await manager.enable()
        try manager.requireEnabled()
        #expect(registration.registerCount == 3)
        registration.blockedBySystem = true
        #expect(throws: (any Error).self) { try manager.requireEnabled() }
    }

    @Test func tunUsesBrokerForProviderDnsAndConfirmedStop() async throws {
        let fixture = Fixture()
        fixture.start()
        try await wait { fixture.controller.state != .starting }
        #expect(fixture.controller.state == .tun)
        #expect(fixture.controller.processIdentifier == nil)
        let resolver = try #require(fixture.controller.subscriptionHostResolver)
        #expect(try await resolver("example.invalid") == ["203.0.113.7"])
        #expect(fixture.channel.requests.contains(.resolve(host: "example.invalid")))
        await fixture.controller.stop()
        #expect(fixture.controller.state == .stopped)
        #expect(!fixture.controller.hasOwnedSession)
        #expect(fixture.channel.closed)
        #expect(!FileManager.default.fileExists(atPath: fixture.root.path))
    }

    @Test func liveReadingsFollowTheConnection() async throws {
        let fixture = Fixture()
        fixture.start()
        try await wait { fixture.controller.reading.latency == .milliseconds(46) && !fixture.controller.reading.history.isEmpty }
        #expect(fixture.controller.reading.download == 2_000)
        #expect(fixture.controller.connectedSince != nil)
        await fixture.controller.stop()
        #expect(fixture.controller.reading == LiveReading())
        #expect(fixture.controller.connectedSince == nil)
    }

    @Test func finalCountersAreCommittedOnceWhenNoWindowIsWatching() async throws {
        let fixture = Fixture()
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        fixture.controller.traffic = TrafficStore(directory: folder)
        fixture.start()
        try await wait { fixture.controller.reading.download == 2_000 }
        await fixture.controller.stop()
        let ledger = TrafficStore(directory: folder).ledger
        #expect(ledger.days[TrafficStore.day()]?.total == 14_000)
        #expect(fixture.channel.requests.contains(.snapshot))
        #expect(fixture.channel.requests.last == .stop)
    }

    @Test func pausedHistoryKeepsLinkAndWatcherLiveWithoutRetainingCounters() async throws {
        let fixture = Fixture()
        let name = "WeavePausedController.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: name))
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(name)
        defer {
            defaults.removePersistentDomain(forName: name)
            try? FileManager.default.removeItem(at: folder)
        }
        let store = TrafficStore(directory: folder, defaults: defaults)
        store.setRetention(.paused)
        fixture.controller.traffic = store
        fixture.start()
        try await wait { fixture.controller.reading.latency == .milliseconds(46) }
        #expect(fixture.controller.state == .tun)
        #expect(!fixture.channel.requests.contains(.traffic))
        #expect(!fixture.channel.requests.contains(.snapshot))
        #expect(!fixture.channel.requests.contains(.connections))
        fixture.controller.watchingConnections = true
        try await wait { fixture.channel.requests.contains(.connections) }
        #expect(fixture.channel.requests.contains(.traffic))
        #expect(store.ledger.days.isEmpty)
        fixture.controller.watchingConnections = false
        let finalSnapshots = fixture.channel.requests.filter { $0 == .snapshot }.count
        await fixture.controller.stop()
        #expect(fixture.controller.state == .stopped)
        #expect(fixture.channel.requests.filter { $0 == .snapshot }.count == finalSnapshots)
        #expect(store.ledger.days.isEmpty)
    }

    @Test func filteredCloseRejectsMalformedIDsAndStaleSessionsBeforeRPC() async throws {
        let fixture = Fixture()
        fixture.start()
        try await wait { fixture.controller.state == .tun }
        let session = fixture.controller.sessionID
        let id = UUID().uuidString
        let stale = await fixture.controller.closeConnection(nil, session: UUID())
        let invalid = await fixture.controller.closeConnection("", session: session)
        let sent = await fixture.controller.closeConnection(id, session: session)
        #expect(!stale && !invalid && sent)
        #expect(!fixture.channel.requests.contains(.closeConnection(id: nil)))
        #expect(fixture.channel.requests.contains(.closeConnection(id: id)))
        await fixture.controller.stop()
    }

    @Test func wakeEventsCoalesceAndAnExpiredDeadlineStopsOnlyOnce() async throws {
        let fixture = Fixture()
        fixture.start()
        try await wait { fixture.controller.reading.latency == .milliseconds(46) }
        let name = "weave.wake." + UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: name))
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(name)
        defer {
            defaults.removePersistentDomain(forName: name)
            try? FileManager.default.removeItem(at: folder)
        }
        let model = AppModel(core: fixture.controller, defaults: defaults, traffic: TrafficStore(directory: folder),
                             policyStore: PolicyStore(file: folder.appendingPathComponent("policies")))
        let count = fixture.channel.requests.filter { $0 == .latency }.count
        model.scheduleDisconnect(minutes: 30)
        model.wokeUp()
        model.wokeUp()
        try await wait(attempts: 550) { fixture.channel.requests.filter { $0 == .latency }.count > count }
        #expect(fixture.channel.requests.filter { $0 == .latency }.count == count + 1)
        #expect(fixture.controller.state == .tun)
        model.wokeUp(now: .distantFuture)
        model.wokeUp(now: .distantFuture)
        #expect(model.disconnectAt == nil)
        try await wait { fixture.controller.state == .stopped }
        #expect(fixture.channel.requests.filter { $0 == .stop }.count == 1)
        await model.shutdown()
    }

    @Test func changesGoIntoTheRunningSession() async throws {
        let fixture = Fixture()
        let name = "weave.live." + UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: name))
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(name)
        defer {
            defaults.removePersistentDomain(forName: name)
            try? FileManager.default.removeItem(at: folder)
        }
        let vault = SubscriptionVault(directory: folder, keyStore: Key())
        try await vault.importTransfer([TransferSubscription(name: "One", source: "file://fixture", payload:
            "proxies: [{name: A, type: http, server: 127.0.0.1, port: 9}, {name: B, type: http, server: 127.0.0.1, port: 9}]")])
        let model = AppModel(vault: vault, core: fixture.controller, defaults: defaults, traffic: TrafficStore(directory: folder),
                             policyStore: PolicyStore(file: folder.appendingPathComponent("policies")))
        try await wait { !model.nodeCacheLoading && fixture.controller.state == .stopped }
        model.connect()
        try await wait { fixture.controller.state == .tun }
        let session = fixture.controller.sessionID
        func reloads() -> [(node: String?, plan: RoutingPlan)] {
            fixture.channel.requests.compactMap { if case let .reload(_, node, plan) = $0 { (node, plan) } else { nil } }
        }

        // Changes made together arrive together, on the session that is there.
        model.selectNode("B")
        model.updateRouting { $0.rules.append(LocalRule(kind: .suffix, value: "example.com", exit: .reject)) }
        try await wait { reloads().count == 1 }
        #expect(reloads()[0].node == "B")
        #expect(reloads()[0].plan.rules == [.init(.suffix, "example.com", .reject)])
        try await wait { !model.reconnectNeeded && fixture.controller.activeBuild?.plan.rules.count == 1 }

        // A fixed port waits for the next session; what was changed with it does not.
        model.updateRouting { $0.fixedPort = 7890; $0.blockQUIC = true }
        try await wait { model.reconnectNeeded }
        #expect(reloads().count == 2 && reloads()[1].plan.blockQUIC && reloads()[1].plan.mixedPort == 0)
        model.updateRouting { $0.fixedPort = nil }
        try await wait { !model.reconnectNeeded }

        fixture.channel.refusesReload = true
        model.updateRouting { $0.ipv6 = false }
        try await wait { model.reconnectNeeded }
        #expect(fixture.controller.activeBuild?.plan.ipv6 == true)
        fixture.channel.refusesReload = false

        // What a temporary rule let through is closed when it ends.
        model.updateRouting { $0.rules = [LocalRule(kind: .suffix, value: "example.org", exit: .direct, expires: Date().addingTimeInterval(1.5))] }
        try await wait(attempts: 500) { fixture.channel.requests.contains(.closeConnection(id: nil)) }
        #expect(fixture.controller.activeBuild?.plan.rules.isEmpty == true)
        #expect(fixture.controller.state == .tun && fixture.controller.sessionID == session)
        #expect(!fixture.channel.requests.contains(.stop))
        await model.shutdown()
    }

    private struct Key: SubscriptionKeyStore {
        func loadKey(createIfMissing: Bool) throws -> SymmetricKey { SymmetricKey(size: .bits256) }
    }

    @Test func flatHistoryKeepsAllTicksWithoutRefreshingTheFullHomeScreen() {
        let meter = LiveMeter()
        meter.watch(.home, true)
        for tick in 1...40 {
            let before = meter.reading
            meter.update { $0.record(upload: 0, download: 0) }
            #expect(meter.reading.history.count == tick)
            let changed = meter.reading.changesDisplay(from: before)
            #expect(changed == (tick <= 2))
        }
        let idle = meter.reading
        meter.update { $0.record(upload: 1, download: 3) }
        #expect(meter.reading.changesDisplay(from: idle))
        let burst = meter.reading
        meter.update { $0.record(upload: 1, download: 3) }
        #expect(meter.reading.changesDisplay(from: burst))
        meter.watch(.home, false)
        meter.update { $0.latency = .failed }
        #expect(meter.exit.latency == .failed)
        meter.update { $0 = LiveReading() }
        #expect(meter.exit.latency == .unknown)
    }

    @Test func simultaneousWindowsHaveIndependentDemandAndCloseCleanly() {
        let meter = LiveMeter()
        meter.watch(.home, true)
        meter.watch(.mini, true)
        meter.watch(.menu, true)
        meter.watch(.home, false)
        meter.watch(.mini, false)
        #expect(meter.watched)
        meter.watch(.menu, false)
        #expect(!meter.watched)
    }

    @Test func stopFailureRetainsTheSessionForRetryAndPreventsUnregistration() async throws {
        let fixture = Fixture(stopReplies: [.failure(.stopFailed), .state(.stopped, mixedPort: nil)])
        fixture.start()
        try await wait { fixture.controller.state == .tun }
        await fixture.controller.disableService()
        #expect(fixture.controller.state == .failed)
        #expect(fixture.controller.hasOwnedSession)
        #expect(!fixture.channel.closed)
        #expect(fixture.registration.unregisterCount == 0)
        await fixture.controller.disableService()
        #expect(fixture.controller.state == .stopped)
        #expect(fixture.registration.unregisterCount == 1)
    }

    @Test func serviceDeathUpdatesTheGuiWithoutLocalFallback() async throws {
        let fixture = Fixture(statusReply: .state(.failed, mixedPort: nil))
        fixture.start()
        try await wait { fixture.controller.state == .tun }
        await fixture.controller.checkServiceConnection()
        #expect(fixture.controller.state == .failed)
        #expect(!fixture.channel.closed)
        #expect(fixture.controller.hasOwnedSession)
        #expect(fixture.controller.processIdentifier == nil)
        #expect(fixture.controller.subscriptionHostResolver == nil)
        await fixture.controller.stop()
        #expect(fixture.controller.state == .stopped)
    }

    @Test func aBlockLeftByADeadCoreIsShownUntilReleased() async throws {
        let fixture = Fixture(statusReply: .state(.failed, mixedPort: nil))
        fixture.channel.blocked = true
        fixture.start()
        try await wait { fixture.controller.state == .tun }
        await fixture.controller.checkServiceConnection()
        #expect(fixture.controller.blocking)
        await fixture.controller.releaseBlock()
        #expect(!fixture.controller.blocking)
        #expect(fixture.channel.requests.contains(.unblock))
        await fixture.controller.stop()
    }

    @Test func lostTransportNeverClaimsAConfirmedStop() async throws {
        let fixture = Fixture()
        fixture.start()
        try await wait { fixture.controller.state == .tun }
        fixture.disconnect?()
        try await wait { fixture.controller.state == .failed }
        await fixture.controller.stop()
        #expect(fixture.controller.state == .failed)
        #expect(fixture.controller.message.contains("尚未确认退出"))
    }

    @Test func cancellingAnInFlightStartCannotPublishConnectedState() async throws {
        let fixture = Fixture(delayStart: true)
        fixture.start()
        try await wait { fixture.channel.startPending }
        let stopping = Task { await fixture.controller.stop() }
        await Task.yield()
        fixture.channel.finishStart()
        await stopping.value
        #expect(fixture.controller.state == .stopped)
        #expect(fixture.channel.closed)
        #expect(fixture.channel.requests.contains(.stop))
    }

    @Test func stoppingDuringAHealthQueryDoesNotInvalidateTheStopChannel() async throws {
        let fixture = Fixture(delayStatus: true)
        fixture.start()
        try await wait(attempts: 500) { fixture.channel.statusPending }
        await fixture.controller.stop()
        #expect(fixture.controller.state == .stopped)
        #expect(fixture.channel.requests.contains(.stop))
        #expect(fixture.channel.closed)
    }

    private func wait(attempts: Int = 200, _ condition: () -> Bool) async throws {
        for _ in 0..<attempts {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        try #require(condition())
    }

    private final class Registration: CoreServiceRegistration {
        var status: CoreServiceStatus = .notInstalled
        var blockedBySystem = false
        var refusal: (any Error)?
        var registerCount = 0, unregisterCount = 0
        func register() async throws {
            registerCount += 1
            if let refusal { throw refusal }
            status = .enabled
        }
        func unregister() async throws { unregisterCount += 1; status = .notInstalled }
    }

    @MainActor private final class Fixture {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("WeaveGuiBroker-\(UUID())")
        let registration = Registration()
        let channel: Channel
        var disconnect: (@Sendable () -> Void)?
        var controller: MihomoController!
        let subscription = MacSubscription(id: UUID(), name: "Fixture", source: "fixture", payload:
            "proxies: [{name: fixture, type: http, server: 127.0.0.1, port: 9}]", nodeCount: 1, updatedAt: .distantPast)

        init(manager: CoreServiceManager? = nil, stopReplies: [BrokerReply] = [.state(.stopped, mixedPort: nil)],
             statusReply: BrokerReply = .state(.running, mixedPort: 17890), delayStart: Bool = false, delayStatus: Bool = false) {
            registration.status = .enabled
            channel = Channel(stopReplies: stopReplies, statusReply: statusReply, delayStart: delayStart, delayStatus: delayStatus)
            let proxy = SystemProxyManager(transactionURL: root.appendingPathComponent("proxy.json"), runCommand: { _, _ in
                Issue.record("TUN tests must never change system proxy settings")
                throw BrokerFailure.unavailable
            })
            controller = MihomoController(systemProxy: proxy, runtimeRoot: root,
                serviceManager: manager ?? CoreServiceManager(registration: registration, validateIdentity: {}),
                brokerFactory: { [weak self] callback in
                    guard let self else { throw BrokerFailure.unavailable }
                    self.disconnect = callback
                    return self.channel
                })
        }
        func start() {
            controller.start(subscriptions: [subscription], selectedSubscriptionID: subscription.id,
                selectedNodeName: "fixture", availableNodeNames: ["fixture"], preferTun: true)
        }
    }

    private final class Channel: TunBrokerChannel, @unchecked Sendable {
        private let lock = NSLock()
        private var recorded: [BrokerRequest] = []
        private var isClosed = false
        var blocked = false
        var refusesReload = false
        private var stops: [BrokerReply]
        private let statusReply: BrokerReply
        private let delayStart: Bool
        private let delayStatus: Bool
        private var cancelledStatus = false
        private var pendingStatus: CheckedContinuation<BrokerReply, Error>?
        var statusPending: Bool { lock.withLock { pendingStatus != nil } }
        private var pending: CheckedContinuation<BrokerReply, Never>?
        var requests: [BrokerRequest] { lock.withLock { recorded } }
        var closed: Bool { lock.withLock { isClosed } }
        var startPending: Bool { lock.withLock { pending != nil } }
        init(stopReplies: [BrokerReply], statusReply: BrokerReply, delayStart: Bool, delayStatus: Bool) {
            stops = stopReplies; self.statusReply = statusReply; self.delayStart = delayStart; self.delayStatus = delayStatus
        }
        func send(_ request: BrokerRequest) async throws -> BrokerReply {
            lock.withLock { recorded.append(request) }
            switch request {
            case .start:
                if delayStart { return await withCheckedContinuation { c in lock.withLock { pending = c } } }
                return .state(.running, mixedPort: 17890)
            case .reload: return refusesReload ? .failure(.invalidProfile) : .state(.running, mixedPort: 17890)
            case .stop:
                try await Task.sleep(for: .milliseconds(20))
                guard !closed else { throw BrokerTransportError.disconnected }
                return lock.withLock { stops.isEmpty ? .failure(.stopFailed) : stops.removeFirst() }
            case .status:
                if delayStatus {
                    return try await withTaskCancellationHandler {
                        try await withCheckedThrowingContinuation { c in
                            lock.withLock {
                                if cancelledStatus { c.resume(throwing: CancellationError()) }
                                else { pendingStatus = c }
                            }
                        }
                    } onCancel: { self.cancelStatus() }
                }
                return statusReply
            case .resolve: return .addresses(["203.0.113.7"])
            case .traffic: return .traffic(CoreTraffic(upload: 1_000, download: 2_000, totalUpload: 5_000, totalDownload: 9_000))
            case .latency, .probe: return .latency(milliseconds: 46)
            case .connections: return .connections([])
            case .snapshot: return .snapshot([], upload: 5_000, download: 9_000)
            case .closeConnection: return .done
            case .unblock:
                lock.withLock { blocked = false }
                return .done
            case .blocking: return .blocking(lock.withLock { blocked })
            }
        }
        func finishStart() {
            let continuation = lock.withLock { let value = pending; pending = nil; return value }
            continuation?.resume(returning: .state(.running, mixedPort: 17890))
        }
        private func cancelStatus() {
            let continuation = lock.withLock {
                cancelledStatus = true
                let value = pendingStatus; pendingStatus = nil; return value
            }
            continuation?.resume(throwing: CancellationError())
        }
        func close() { lock.withLock { isClosed = true }; finishStart(); cancelStatus() }
    }
}
