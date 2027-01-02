import WeaveCoreRuntime
import WeaveCoreBroker
import Combine
import Foundation

@MainActor
final class MihomoController: ObservableObject {
    @Published private(set) var state: MacConnectionState = .stopped {
        didSet { if oldValue.isConnected != state.isConnected { connectionChanged() } }
    }
    /// Local cleanup has an intermediate stopping state. Report only a real loss
    /// after restoring a proxy that still belonged to this session.
    var onLocalProxyFailure: () -> Void = {}
    let live = LiveMeter()
    var reading: LiveReading { live.reading }
    @Published private(set) var connectedSince: Date?
    private var telemetry: Task<Void, Never>?
    /// Where daily traffic totals are added; nil keeps none.
    var traffic: TrafficStore? {
        didSet {
            oldValue?.onPolicyChanged = {}
            traffic?.onPolicyChanged = { [weak self] in self?.pause?.cancel() }
            pause?.cancel()
        }
    }
    private var latencyRequested = false
    @Published private(set) var message = "尚未连接"
    /// The service is keeping traffic off the network outside the tunnel.
    @Published private(set) var blocking = false
    /// What the running core carries, busiest first; only read while a page shows it.
    let feed = ConnectionFeed()
    var connections: [CoreConnection] { feed.connections }
    var watchingConnections = false {
        didSet {
            if watchingConnections { pause?.cancel() } else { feed.show([]) }
        }
    }
    /// The wait before the next reading, cut short as soon as someone looks.
    private var pause: Task<Void, Never>?
    /// How the session was started; nil while nothing runs.
    private(set) var activeBuild: RoutingBuild?

    private var process: CoreProcess?
    private var runtime: MacRuntime?
    private var startTask: Task<Void, Never>?
    private var reloadTask: Task<Bool, Never>?
    private let quality = ExitQuality()
    private var stopTask: (id: UUID, task: Task<Void, Never>)?
    private var operationID = UUID()
    private var activeLaunchID: UUID?
    private let systemProxy: SystemProxyManager
    private let providedExecutable: URL?
    private let runtimeRoot: URL
    let serviceManager: CoreServiceManager
    private let brokerFactory: (@escaping @Sendable () -> Void) throws -> any TunBrokerChannel
    private var broker: (any TunBrokerChannel)?
    private var brokerID: UUID?
    private var serviceMonitor: Task<Void, Never>?
    private var serviceStopUnconfirmed = false

    init(systemProxy: SystemProxyManager = SystemProxyManager(), executable: URL? = nil, runtimeRoot: URL = RuntimeDirectory.defaultRoot,
         serviceManager: CoreServiceManager? = nil,
         brokerFactory: @escaping (@escaping @Sendable () -> Void) throws -> any TunBrokerChannel = { try BrokerClient(onDisconnect: $0) }) {
        self.systemProxy = systemProxy
        providedExecutable = executable
        self.runtimeRoot = runtimeRoot
        self.serviceManager = serviceManager ?? CoreServiceManager()
        self.brokerFactory = brokerFactory
        live.onWatched = { [weak self] in self?.pause?.cancel() }
    }

    func recoverSystemProxy() async {
        guard !state.isActive else { return }
        let operation = UUID()
        operationID = operation
        state = .stopping
        let result = await systemProxy.restore()
        let detail = await restorationMessage(result)
        guard operationID == operation else { return }
        message = detail
        state = result == .failed ? .failed : .stopped
    }

    var hasOwnedSession: Bool { process != nil || broker != nil }

    var coreAvailable: Bool { executableURL != nil }
    var processIdentifier: Int32? { process?.processIdentifier }

    var subscriptionHostResolver: SubscriptionHostResolver? {
        if state == .tun, let broker {
            return { host in
                switch try await broker.send(.resolve(host: host)) {
                case let .addresses(addresses): return addresses
                case let .failure(error): throw error
                default: throw BrokerTransportError.invalidReply
                }
            }
        }
        guard state.isConnected, let runtime, let process, process.isRunning else { return nil }
        let resolver = CoreDNSResolver(controllerPort: runtime.controllerPort, secret: runtime.secret, processID: process.processIdentifier)
        return { host in try await resolver.resolve(host) }
    }

    func start(
        subscriptions: [MacSubscription],
        selectedSubscriptionID: UUID?,
        selectedNodeName: String?,
        availableNodeNames: [String],
        preferTun: Bool,
        build: RoutingBuild? = nil,
    ) {
        guard process == nil, broker == nil, stopTask == nil, !state.isActive else { return }
        guard !subscriptions.isEmpty else {
            state = .failed
            message = "请先导入至少一个 Clash 订阅"
            return
        }
        guard let selected = subscriptions.first(where: { $0.id == selectedSubscriptionID }) else {
            state = .failed
            message = "请先选择订阅"
            return
        }
        if let selectedNodeName,
           !availableNodeNames.contains(selectedNodeName) {
            state = .failed
            message = "所选节点已不存在，请重新选择"
            return
        }
        if serviceStopUnconfirmed && !preferTun {
            state = .failed
            message = "上一 TUN 会话尚未确认停止，请先检查后台服务后再切换模式"
            return
        }
        let build = build ?? RoutingBuild(plan: RoutingPlan(), subscriptions: [selected.id])
        activeBuild = build.retained
        let plan = build.plan
        if preferTun {
            startService(provider: selected.payload, node: selectedNodeName, plan: plan)
            return
        }
        guard let executableURL else {
            state = .failed
            message = "未找到 Apple Silicon Mihomo 核心；连接入口保持关闭"
            return
        }
        state = .starting
        let operation = UUID()
        operationID = operation
        message = preferTun ? "正在准备全设备 TUN" : "正在准备本地代理"
        startTask?.cancel()
        let runtimeRoot = self.runtimeRoot
        let geodata = WeaveResources.geodata
        startTask = Task {
            do {
                let runtime = try await Task.detached(priority: .userInitiated) {
                    let runtime = try CoreRuntime.prepare(
                        provider: try ClashProviderSanitizer.sanitize(selected.payload),
                        selectedNodeName: selectedNodeName,
                        plan: plan,
                        geodata: geodata,
                        enableTun: preferTun,
                        root: runtimeRoot,
                    )
                    do {
                        _ = try BoundedCommand.run(executable: executableURL.path, arguments: ["-t", "-d", runtime.directory.url.path, "-f", runtime.directory.url.appendingPathComponent("config.yaml").path], timeout: 10)
                        return runtime
                    } catch {
                        _ = try? runtime.directory.removeAfterCoreExit()
                        throw error
                    }
                }.value
                guard operationID == operation, !Task.isCancelled else {
                    try runtime.directory.removeAfterCoreExit()
                    return
                }
                self.runtime = runtime
                try await launch(
                    executableURL: executableURL,
                    runtime: runtime,
                    enableTun: preferTun,
                )
            } catch is CancellationError {
                return
            } catch {
                guard operationID == operation else { return }
                // Never silently fall back while TUN is requested: that would leave IPv4,
                // IPv6 or DNS outside the selected proxy while the UI appears connected.
                state = .failed
                message = preferTun
                    ? L("双栈 TUN 启动失败 · %@", describe(error))
                    : error.localizedDescription
                cleanupRuntime()
            }
        }
    }

    private func launch(executableURL: URL, runtime: MacRuntime, enableTun: Bool) async throws {
        let launchID = UUID()
        let task = try CoreProcess(executable: executableURL, runtime: runtime) { [weak self] in
            Task { @MainActor in
                guard let self, self.activeLaunchID == launchID else { return }
                self.process = nil
                self.activeLaunchID = nil
                let operation = UUID()
                self.operationID = operation
                self.startTask?.cancel()
                let wasConnected = self.state == .localProxy
                self.state = .stopping
                await self.quality.stop()
                let result = await self.systemProxy.restore()
                let detail = await self.restorationMessage(result)
                guard self.operationID == operation else { return }
                self.message = L("核心意外退出 · %@", detail)
                self.cleanupRuntime()
                self.state = .failed
                if wasConnected && result == .restored { self.onLocalProxyFailure() }
            }
        }
        process = task
        activeLaunchID = launchID
        do {
            try await CoreRuntime.waitUntilReady(runtime: runtime, pid: task.processIdentifier, requireTun: enableTun)
            try Task.checkCancellation()
            guard activeLaunchID == launchID, task.isRunning else { throw CancellationError() }
            if !enableTun {
                try await systemProxy.enable(port: Int(runtime.mixedPort))
            }
            try Task.checkCancellation()
            guard activeLaunchID == launchID, task.isRunning else { throw CancellationError() }
        } catch {
            if activeLaunchID == launchID { await terminateCurrentProcess() }
            await systemProxy.restore()
            cleanupRuntime()
            throw error
        }
        state = enableTun ? .tun : .localProxy
        message = enableTun
            ? "双栈 TUN 路由已就绪 · 外网连通性尚未验证"
            : L("系统代理已启用 · 127.0.0.1:%@ · 外网连通性尚未验证", runtime.mixedPort.description)
        await quality.follow(runtime)
    }

    /// Gives the running session a new configuration in place: the tunnel, the system proxy and open
    /// connections stay. False when the session still runs what it had before.
    func reload(provider: String, selectedNodeName: String?, build: RoutingBuild) async -> Bool {
        guard state.isConnected, stopTask == nil, reloadTask == nil,
              activeBuild.map({ build.plan.canReplace($0.plan) }) == true else { return false }
        let operation = operationID
        let task = Task {
            do {
                let payload = try await Task.detached(priority: .userInitiated) { try ClashProviderSanitizer.sanitize(provider) }.value
                try Task.checkCancellation()
                if state == .tun, let broker {
                    guard case .state(.running, _) = try await broker.send(.reload(provider: payload, node: selectedNodeName, plan: build.plan)) else { return false }
                } else if state == .localProxy, let runtime, process?.isRunning == true {
                    let next = try await CoreRuntime.reload(runtime, provider: payload, selectedNodeName: selectedNodeName, plan: build.plan,
                                                            geodata: WeaveResources.geodata, enableTun: false)
                    guard operationID == operation else { return false }
                    self.runtime = next
                    await quality.follow(next)
                } else { return false }
                return operationID == operation && state.isConnected
            } catch { return false }
        }
        reloadTask = task
        let applied = await task.value
        reloadTask = nil
        guard applied else { return false }
        activeBuild = build.retained
        measureLatency()
        return true
    }

    /// The port programs can be pointed at; nil when nothing listens for this user.
    var localPort: UInt16? { state.isConnected ? runtime?.mixedPort ?? servicePort : nil }
    private var servicePort: UInt16?

    private func startService(provider: String, node: String?, plan: RoutingPlan) {
        do { try serviceManager.requireEnabled() }
        catch { state = .failed; message = error.localizedDescription; return }
        state = .starting
        message = "正在通过已授权服务建立双栈 TUN"
        let operation = UUID()
        operationID = operation
        let identity = UUID()
        brokerID = identity
        startTask = Task {
            do {
                let channel = try brokerFactory { [weak self] in
                    Task { @MainActor in self?.serviceDisconnected(identity) }
                }
                broker = channel
                let provider = try await Task.detached(priority: .userInitiated) {
                    try ClashProviderSanitizer.sanitize(provider)
                }.value
                try Task.checkCancellation()
                let reply = try await channel.send(.start(provider: provider, node: node, plan: plan))
                try Task.checkCancellation()
                guard operationID == operation, brokerID == identity else { return }
                switch reply {
                case let .state(.running, port):
                    servicePort = port
                    serviceStopUnconfirmed = false
                    blocking = plan.killSwitch
                    state = .tun
                    message = "双栈 TUN 路由已就绪 · 外网连通性尚未验证"
                    serviceMonitor = Task { [weak self] in
                        while !Task.isCancelled {
                            do { try await Task.sleep(for: .seconds(2), tolerance: .seconds(1)) } catch { return }
                            guard let self, self.brokerID == identity else { return }
                            await self.checkServiceConnection()
                        }
                    }
                case let .failure(error): throw error
                default: throw BrokerTransportError.invalidReply
                }
            } catch {
                guard operationID == operation, brokerID == identity else { return }
                // Transport failure may precede remote cleanup; never claim it is stopped.
                if error as? BrokerFailure == .stopFailed {
                    serviceStopUnconfirmed = true
                } else {
                    serviceStopUnconfirmed = !(error is BrokerFailure)
                    closeBroker()
                }
                state = .failed
                message = L("TUN 启动失败 · %@", describe(error))
                await refreshBlocking()
            }
        }
    }

    func checkServiceConnection() async {
        guard state == .tun, let broker, let identity = brokerID else { return }
        do {
            let reply = try await broker.send(.status)
            guard brokerID == identity, state == .tun else { return }
            // Too many requests at once says nothing about the core; ask again later.
            if reply == .failure(.busy) { return }
            guard case .state(.running, _) = reply else {
                serviceStopUnconfirmed = reply != .state(.stopped, mixedPort: nil)
                serviceMonitor?.cancel()
                serviceMonitor = nil
                if !serviceStopUnconfirmed { closeBroker() }
                state = .failed
                message = "TUN 核心已停止或发生故障，请检查服务后重新连接"
                await refreshBlocking()
                return
            }
        } catch {
            // Stopping cancels this query while preserving the channel for the stop RPC.
            guard !Task.isCancelled, state == .tun, brokerID == identity,
                  error as? BrokerTransportError != .busy else { return }
            serviceDisconnected(identity)
        }
    }

    private func serviceDisconnected(_ identity: UUID) {
        guard brokerID == identity else { return }
        serviceStopUnconfirmed = true
        closeBroker()
        state = .failed
        serviceManager.refresh()
        message = "TUN 服务连接中断，停止结果尚未确认；请检查后台服务状态"
        Task { await refreshBlocking() }
    }

    private func closeBroker() {
        brokerID = nil
        let channel = broker
        broker = nil
        serviceMonitor?.cancel()
        serviceMonitor = nil
        channel?.close()
    }

    func stop() async {
        let operation: (id: UUID, task: Task<Void, Never>)
        if let stopTask { operation = stopTask }
        else {
            operationID = UUID()
            startTask?.cancel()
            reloadTask?.cancel()
            let pendingStart = startTask, pendingReload = reloadTask
            serviceMonitor?.cancel()
            let previous = state
            activeLaunchID = nil
            state = .stopping
            message = "正在停止代理并恢复网络设置"
            let shutdown = Task {
                // A closed window may not have polled for ten seconds. Read the
                // last cumulative totals before tearing down the owned session.
                if previous.isConnected, let traffic, traffic.recording {
                    let epoch = traffic.policyEpoch
                    let sample = Task { await self.sampleSnapshot(for: previous) }
                    let deadline = Task {
                        do { try await Task.sleep(for: .milliseconds(250)) } catch { return }
                        sample.cancel()
                    }
                    if let final = await sample.value {
                        traffic.recordSnapshot(totalUpload: final.upload, totalDownload: final.download,
                                               connections: final.connections, epoch: epoch)
                    }
                    deadline.cancel()
                }
                self.traffic?.sessionEnded()
                // It may still be writing into the session's directory.
                _ = await pendingReload?.value
                await terminateCurrentProcess()
                await pendingStart?.value
                await quality.stop()
                startTask = nil
                if let channel = broker {
                    do {
                        let reply = try await channel.send(.stop)
                        guard reply == .state(.stopped, mixedPort: nil) else {
                            state = .failed
                            message = "TUN 核心尚未确认退出，请重试停止"
                            return
                        }
                        serviceStopUnconfirmed = false
                        closeBroker()
                    } catch {
                        serviceStopUnconfirmed = true
                        closeBroker()
                    }
                }
                let result = await systemProxy.restore()
                message = await restorationMessage(result)
                cleanupRuntime()
                state = result == .failed ? .failed : .stopped
                if process != nil || serviceStopUnconfirmed {
                    state = .failed
                    message = "核心尚未确认退出；请检查服务状态或重试停止"
                }
            }
            operation = (UUID(), shutdown)
            stopTask = operation
        }
        await operation.task.value
        if stopTask?.id == operation.id { stopTask = nil }
    }

    func disableService() async {
        await stop()
        guard state == .stopped else {
            message = "请先确认当前核心已停止，再停用 TUN 服务"
            return
        }
        await serviceManager.disable()
        // Removing the service lifts its block.
        if serviceManager.status == .notInstalled { blocking = false }
    }

    func refreshBlocking() async {
        if case let .blocking(active)? = await askService(.blocking) { blocking = active }
    }

    func releaseBlock() async {
        switch await askService(.unblock) {
        case .done?: blocking = false
        case .failure?: message = "无法解除断网保护；卸载 TUN 服务或重启 Mac 可以恢复网络"
        default: break
        }
    }

    /// Over the session's channel, or a short-lived one when nothing is running.
    private func askService(_ request: BrokerRequest) async -> BrokerReply? {
        if let broker { return try? await broker.send(request) }
        serviceManager.refresh()
        guard serviceManager.status != .notInstalled, let channel = try? brokerFactory({}) else { return nil }
        defer { channel.close() }
        return try? await channel.send(request)
    }

    /// The session could not be prepared.
    func refuse(_ reason: String) {
        guard process == nil, broker == nil, !state.isActive else { return }
        state = .failed
        message = reason
    }

    /// Measures the exit again on the next telemetry turn.
    func measureLatency() {
        guard state.isConnected else { return }
        live.update { $0.latency = .measuring }
        latencyRequested = true
        pause?.cancel()
    }

    private func connectionChanged() {
        telemetry?.cancel()
        telemetry = nil
        pause?.cancel()
        live.update { $0 = LiveReading() }
        feed.show([])
        connectedSince = state.isConnected ? Date() : nil
        guard state.isConnected else {
            if state != .stopping || !hasOwnedSession { traffic?.sessionEnded() }
            return
        }
        traffic?.sessionStarted()
        latencyRequested = true
        live.update { $0.latency = .measuring }
        // One request at a time, so readings never crowd out the service's other calls.
        telemetry = Task { [weak self] in
            var turn = 0
            var intervalRates = TrafficInterval()
            while !Task.isCancelled {
                guard let self else { return }
                if self.latencyRequested {
                    self.latencyRequested = false
                    let value = await self.sampleLatency()
                    guard !Task.isCancelled else { return }
                    self.live.update { $0.latency = value.map { $0 == 0 ? .failed : .milliseconds(Int($0)) } ?? .unknown }
                }
                // /traffic waits a second for its first line. Hidden windows and
                // diagnostics need both counters and attribution, available in one
                // immediate /connections reply. Keep the original path as fallback.
                let archive = self.traffic?.recording == true
                let epoch = self.traffic?.policyEpoch
                // Paused archive + no interested window means no traffic or
                // connection polls. Latency requests and link ownership remain live.
                if self.traffic?.recording == false && !self.live.watched && !self.watchingConnections {
                    intervalRates = TrafficInterval()
                    await self.rest(for: .seconds(10))
                    continue
                }
                let started = ContinuousClock.now
                let background = !self.live.watched && (archive || self.watchingConnections) && turn > 0
                var usedSnapshot = false
                if background, let sample = await self.sampleSnapshot(for: self.state) {
                    guard !Task.isCancelled else { return }
                    if let rates = intervalRates.observe(upload: sample.upload, download: sample.download) {
                        self.live.update { $0.record(upload: rates.upload, download: rates.download) }
                    }
                    if archive {
                        self.traffic?.recordSnapshot(totalUpload: sample.upload, totalDownload: sample.download,
                                                     connections: sample.connections, epoch: epoch)
                    }
                    if self.watchingConnections { self.feed.show(sample.connections) }
                    usedSnapshot = true
                }
                if !usedSnapshot {
                    if let sample = await self.sampleTraffic(), !Task.isCancelled {
                        intervalRates.observe(upload: sample.totalUpload, download: sample.totalDownload)
                        self.live.update { $0.record(upload: Int(sample.upload), download: Int(sample.download)) }
                        if archive {
                            self.traffic?.record(totalUpload: sample.totalUpload, totalDownload: sample.totalDownload, epoch: epoch)
                        }
                    }
                    guard !Task.isCancelled else { return }
                    if self.watchingConnections || (archive && (background || turn % 4 == 0)),
                       let list = await self.sampleConnections(), !Task.isCancelled {
                        if archive { self.traffic?.record(list, epoch: epoch) }
                        if self.watchingConnections { self.feed.show(list) }
                    }
                }
                turn &+= 1
                guard !Task.isCancelled else { return }
                if self.latencyRequested || (usedSnapshot && self.live.watched) { continue }
                let soon = self.live.watched || self.watchingConnections
                // The stream itself paces reads. Avoid an extra second of
                // sleep per sample, but back off on errors and fast replies.
                let elapsed = started.duration(to: .now)
                let interval: Duration = soon ? .milliseconds(850) : .seconds(10)
                if elapsed < interval { await self.rest(for: interval - elapsed) }
            }
        }
    }

    private func rest(for time: Duration) async {
        let pause = Task { _ = try? await Task.sleep(for: time, tolerance: time / 5) }
        self.pause = pause
        await withTaskCancellationHandler { await pause.value } onCancel: { pause.cancel() }
    }

    private func sampleSnapshot(for transport: MacConnectionState) async -> (connections: [CoreConnection], upload: UInt64, download: UInt64)? {
        if transport == .tun, let broker {
            guard case let .snapshot(list, up, down)? = try? await broker.send(.snapshot) else { return nil }
            return (list, up, down)
        }
        guard transport == .localProxy, let runtime, process?.isRunning == true,
              let sample = try? await CoreTelemetry(runtime: runtime).snapshot(),
              let up = sample.upload, let down = sample.download else { return nil }
        return (sample.connections, up, down)
    }

    private func sampleTraffic() async -> CoreTraffic? {
        if state == .tun, let broker {
            guard case let .traffic(value)? = try? await broker.send(.traffic) else { return nil }
            return value
        }
        guard state == .localProxy, let runtime, process?.isRunning == true else { return nil }
        return try? await CoreTelemetry(runtime: runtime).traffic()
    }

    private func sampleLatency() async -> UInt32? {
        if state == .tun, let broker {
            guard case let .latency(milliseconds)? = try? await broker.send(.latency) else { return nil }
            return milliseconds
        }
        guard state == .localProxy, let runtime, process?.isRunning == true else { return nil }
        return await CoreTelemetry(runtime: runtime).latency()
    }

    private func sampleConnections() async -> [CoreConnection]? {
        if state == .tun, let broker {
            guard case let .connections(list)? = try? await broker.send(.connections) else { return nil }
            return list
        }
        guard state == .localProxy, let runtime, process?.isRunning == true else { return nil }
        return try? await CoreTelemetry(runtime: runtime).connections()
    }

    /// Closes one connection, or all of them when the identifier is nil.
    var sessionID: UUID { operationID }

    func closeConnection(_ id: String?, session: UUID) async -> Bool {
        guard session == operationID, !Task.isCancelled else { return false }
        // Mihomo assigns UUIDs. Never turn an empty or malformed row into a collection DELETE.
        if let id, UUID(uuidString: id) == nil { return false }
        if state == .tun, let broker {
            guard case .done? = try? await broker.send(.closeConnection(id: id)) else { return false }
        } else if state == .localProxy, let runtime, process?.isRunning == true {
            do { try await CoreTelemetry(runtime: runtime).close(connection: id) } catch { return false }
        } else { return false }
        return operationID == session
    }

    func refreshConnections(session: UUID) async {
        guard !Task.isCancelled, session == operationID, watchingConnections,
              let list = await sampleConnections(), session == operationID, watchingConnections else { return }
        feed.show(list)
    }

    /// Delay through one node of the running session, by the name the core knows. Zero is no answer.
    func probe(_ proxy: String) async -> UInt32? {
        if state == .tun, let broker {
            guard case let .latency(milliseconds)? = try? await broker.send(.probe(proxy: proxy)) else { return nil }
            return milliseconds
        }
        guard state == .localProxy, let runtime, process?.isRunning == true else { return nil }
        return await CoreTelemetry(runtime: runtime).latency(of: proxy)
    }

    private func restorationMessage(_ result: SystemProxyManager.RestoreResult) async -> String {
        switch result {
        case .restored: L("代理已停止，系统代理恢复完成")
        case .preservedChanges: L("代理已停止；已保留后来修改的网络设置")
        case .failed: L("代理已停止，但部分系统设置尚未恢复：%@", await systemProxy.lastError ?? L("请检查网络设置权限"))
        }
    }

    private func terminateCurrentProcess() async {
        activeLaunchID = nil
        await quality.stop()
        guard let task = process else { return }
        if await task.stop() { process = nil }
    }

    private func cleanupRuntime() {
        guard process == nil, let runtime else { return }
        do {
            if try runtime.directory.removeAfterCoreExit() { self.runtime = nil }
            else { message = L(message) + L(" · 运行目录含未知文件，已保留") }
        } catch { message = L(message) + L(" · 会话配置清理失败，下次启动将重试") }
    }

    var executableURL: URL? {
        let candidates = [
            providedExecutable,
            ProcessInfo.processInfo.environment["WEAVE_MIHOMO_PATH"].map(URL.init(fileURLWithPath:)),
            Bundle.main.url(forAuxiliaryExecutable: "mihomo"),
            Bundle.main.resourceURL?.appendingPathComponent("mihomo"),
        ].compactMap { $0 }
        return candidates.first { FileManager.default.isExecutableFile(atPath: $0.path) }
    }

}
