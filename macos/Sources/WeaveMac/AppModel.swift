import WeaveCoreRuntime
import WeaveCoreBroker
import AppKit
import Combine
import CryptoKit
import Foundation
import Security

@MainActor
final class AppModel: ObservableObject {
    private static let tunEnabledKey = "weave.macos.tun-enabled"
    private static let selectionKey = "weave.macos.connection-selection.v1"
    private static let routingKey = "weave.macos.routing.v1"

    let vault: SubscriptionVault
    let core: MihomoController
    private let defaults: UserDefaults
    private var savedSelection: SavedConnectionSelection

    @Published private(set) var exportLink: TransferLink?
    @Published private(set) var exportMessage = ""
    @Published var importLink = ""
    @Published var importConfirmationCode = ""
    @Published var transferMessage = ""
    @Published var transferBusy = false
    @Published private(set) var selectedSubscriptionID: UUID?
    @Published private(set) var selectedNodeName: String?
    @Published var tunEnabled: Bool
    @Published var directImportBusy = false
    @Published var directImportMessage = "" { didSet { directImportSucceeded = false } }
    @Published private(set) var directImportSucceeded = false
    @Published var editingSubscriptionID: UUID?
    @Published private(set) var refreshingSubscriptionID: UUID?
    @Published private(set) var subscriptions: [MacSubscription] = []
    @Published private(set) var selectedNodes: [String] = []
    @Published private(set) var nodeCacheLoading = false
    @Published var pendingSubscriptionUpdate: PendingSubscriptionUpdate?
    @Published private(set) var selectionNotice: String?
    @Published private(set) var routing = RoutingSettings()
    /// Settings changed since the running session started.
    @Published private(set) var reconnectNeeded = false
    /// Delay of each tested node by name, for the subscription in `testedSubscriptionID`; zero is no answer.
    @Published private(set) var nodeDelays: [String: UInt32] = [:]
    @Published private(set) var testedSubscriptionID: UUID?
    @Published private(set) var testingNodes = false
    private var nodeTest: Task<Void, Never>?
    private var connectTask: Task<Void, Never>?
    let preferences: AppPreferences

    private var transferServer: OneTimeTransferServer?
    private var exportStartTask: Task<Void, Never>?
    private var nodeCache: [UUID: [String]] = [:]
    private var nodeCachePayloads: [UUID: String] = [:]
    private var nodeCacheTask: Task<Void, Never>?
    private var cancellables = Set<AnyCancellable>()

    init(vault: SubscriptionVault? = nil, core: MihomoController? = nil, defaults: UserDefaults = .standard) {
        preferences = AppPreferences(defaults: defaults)
        let saved = defaults.data(forKey: Self.routingKey).flatMap { try? JSONDecoder().decode(RoutingSettings.self, from: $0) }
        _routing = Published(initialValue: saved ?? RoutingSettings())
        self.vault = vault ?? SubscriptionVault()
        self.core = core ?? MihomoController()
        self.defaults = defaults
        tunEnabled = defaults.object(forKey: Self.tunEnabledKey) as? Bool ?? true
        if let data = defaults.data(forKey: Self.selectionKey) {
            do { savedSelection = try JSONDecoder().decode(SavedConnectionSelection.self, from: data) }
            catch {
                savedSelection = SavedConnectionSelection()
                selectionNotice = "无法读取上次出口选择，请重新选择订阅和节点"
            }
        } else {
            savedSelection = SavedConnectionSelection(subscriptionID: self.vault.subscriptions.first?.id)
        }
        subscriptions = self.vault.subscriptions
        selectedSubscriptionID = savedSelection.subscriptionID
        selectedNodeName = savedSelection.node(for: selectedSubscriptionID)
        self.core.objectWillChange
            .sink { [weak self] in self?.objectWillChange.send() }
            .store(in: &cancellables)
        preferences.objectWillChange
            .sink { [weak self] in self?.objectWillChange.send() }
            .store(in: &cancellables)
        self.vault.$subscriptions
            .sink { [weak self] values in
                guard let self else { return }
                if self.subscriptions != values { self.noteChange() }
                self.subscriptions = values
                if self.selectedSubscriptionID == nil, self.selectionNotice == nil, let first = values.first {
                    self.selectSubscription(first.id)
                }
                self.rebuildNodeCache(values)
            }
            .store(in: &cancellables)
        Task { await self.core.recoverSystemProxy() }
    }

    var selectedSubscription: MacSubscription? {
        subscriptions.first { $0.id == selectedSubscriptionID }
    }

    func selectSubscription(_ id: UUID?) {
        savedSelection.subscriptionID = id
        selectedSubscriptionID = id
        selectedNodeName = savedSelection.node(for: id)
        selectedNodes = id.flatMap { nodeCache[$0] } ?? []
        persistSelection()
        noteChange()
    }

    func selectNode(_ name: String?) {
        guard let selectedSubscriptionID else { return }
        savedSelection.nodeNames[selectedSubscriptionID.uuidString] = name
        selectedNodeName = name
        persistSelection()
        noteChange()
    }

    var selectionIssue: String? {
        if selectedSubscriptionID != nil && selectedSubscription == nil { return "上次选择的订阅已不存在，请重新选择" }
        if !nodeCacheLoading, let selectedNodeName, !selectedNodes.contains(selectedNodeName) {
            return L("固定节点“%@”已不存在，请选择新节点或明确选择自动模式", ClashNodeNames.display(selectedNodeName))
        }
        return nil
    }

    private func persistSelection() {
        do {
            defaults.set(try JSONEncoder().encode(savedSelection), forKey: Self.selectionKey)
            selectionNotice = nil
        } catch { selectionNotice = L("出口选择保存失败：%@", error.localizedDescription) }
    }

    func setTunEnabled(_ enabled: Bool) {
        connectTask?.cancel()
        connectTask = nil
        tunEnabled = enabled
        defaults.set(enabled, forKey: Self.tunEnabledKey)
    }

    func toggleConnection() {
        if core.hasOwnedSession || core.state == .starting || connectTask != nil {
            connectTask?.cancel()
            connectTask = nil
            Task { await core.stop() }
        } else {
            connect()
        }
    }

    func connect() {
        guard !nodeCacheLoading, selectionIssue == nil, connectTask == nil,
              !core.hasOwnedSession, !core.state.isActive else { return }
        reconnectNeeded = false
        cancelNodeTest()
        guard let selected = selectedSubscriptionID, subscriptions.contains(where: { $0.id == selected }) else {
            // The controller explains what is missing.
            start(build: nil)
            return
        }
        let settings = routing, values = subscriptions, nodes = nodeCache
        let catalog = settings.services.isEmpty ? nil : ServiceCatalog.bundled
        connectTask = Task {
            do {
                let build = try await Task.detached(priority: .userInitiated) {
                    try RoutingBuilder.build(settings, subscriptions: values, selected: selected,
                                             nodes: nodes, catalog: catalog)
                }.value
                guard !Task.isCancelled else { return }
                connectTask = nil
                // The choices changed while the plan was being built.
                guard selected == selectedSubscriptionID, settings == routing, values == subscriptions else {
                    connect()
                    return
                }
                start(build: build)
            } catch {
                guard !Task.isCancelled else { return }
                connectTask = nil
                core.refuse(error.localizedDescription)
            }
        }
    }

    private func start(build: RoutingBuild?) {
        core.start(
            subscriptions: subscriptions,
            selectedSubscriptionID: selectedSubscriptionID,
            selectedNodeName: selectedNodeName,
            availableNodeNames: selectedNodes,
            preferTun: tunEnabled,
            build: build,
        )
    }

    private var launched = false

    /// Once per launch, after the subscriptions are read and an old system proxy is restored.
    func connectAtLaunchIfNeeded() {
        guard !launched else { return }
        launched = true
        guard preferences.connectAtLaunch else { return }
        Task {
            for _ in 0..<100 where nodeCacheLoading || core.state == .stopping {
                try? await Task.sleep(for: .milliseconds(100))
            }
            if core.state == .stopped { connect() }
        }
    }

    /// Applies changed settings to a running session.
    func reconnect() {
        reconnectNeeded = false
        cancelNodeTest()
        Task {
            await core.stop()
            guard core.state == .stopped else { return }
            connect()
        }
    }

    func updateRouting(_ change: (inout RoutingSettings) -> Void) {
        var next = routing
        change(&next)
        guard next != routing else { return }
        routing = next
        if let data = try? JSONEncoder().encode(next) { defaults.set(data, forKey: Self.routingKey) }
        noteChange()
    }

    private func noteChange() {
        if core.state.isConnected || core.state == .starting { reconnectNeeded = true }
    }

    /// Rules whose exit is gone; their traffic is blocked until the user picks again.
    func exitMissing(_ choice: ExitChoice) -> Bool {
        guard let id = choice.subscriptionID else { return false }
        guard subscriptions.contains(where: { $0.id == id }) else { return true }
        if case let .node(_, name) = choice, let names = nodeCache[id] { return !names.contains(name) }
        return false
    }

    func nodes(of subscription: UUID) -> [String] { nodeCache[subscription] ?? [] }

    /// Whether the running session holds this subscription, so its nodes can be measured.
    func canTest(_ subscription: UUID) -> Bool {
        core.state.isConnected && core.activeBuild?.subscriptions.contains(subscription) == true
    }

    func testNodes(of subscription: UUID) {
        guard canTest(subscription), !testingNodes, let build = core.activeBuild else { return }
        testedSubscriptionID = subscription
        nodeDelays = [:]
        testingNodes = true
        let names = nodes(of: subscription)
        nodeTest = Task {
            // One at a time: the service accepts only a few requests at once.
            for name in names {
                guard !Task.isCancelled, canTest(subscription), let proxy = build.coreName(name, in: subscription) else { break }
                let delay = await core.probe(proxy)
                guard !Task.isCancelled else { return }
                if let delay { nodeDelays[name] = delay }
            }
            testingNodes = false
        }
    }

    func cancelNodeTest() {
        nodeTest?.cancel()
        nodeTest = nil
        testingNodes = false
    }

    private func rebuildNodeCache(_ values: [MacSubscription]) {
        nodeCacheTask?.cancel()
        nodeCacheLoading = true
        let cached = nodeCache
        let payloads = nodeCachePayloads
        nodeCacheTask = Task {
            let worker = Task.detached(priority: .userInitiated) {
                var parsed: [UUID: [String]] = [:]
                for value in values {
                    if Task.isCancelled { return parsed }
                    parsed[value.id] = payloads[value.id] == value.payload ? cached[value.id] : ClashNodeNames.parse(value.payload)
                }
                return parsed
            }
            let parsed = await withTaskCancellationHandler(operation: { await worker.value }, onCancel: { worker.cancel() })
            guard !Task.isCancelled else { return }
            nodeCache = parsed
            nodeCachePayloads = Dictionary(uniqueKeysWithValues: values.map { ($0.id, $0.payload) })
            selectedNodes = selectedSubscriptionID.flatMap { parsed[$0] } ?? []
            nodeCacheLoading = false
        }
    }

    func importSubscriptionURL(name: String, rawURL: String) {
        guard !directImportBusy else { return }
        directImportBusy = true
        directImportMessage = "正在导入订阅"
        Task {
            do {
                let trimmed = rawURL.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmed.lowercased().hasPrefix("weave://lan/") {
                    throw WeaveMacError.message("局域网链接请在“局域网互传”页面输入发送端 6 位短码")
                } else if trimmed.lowercased().hasPrefix("https://") {
                    let imported = try await DirectSubscriptionImporter.fetchHTTPS(trimmed, hostResolver: core.subscriptionHostResolver)
                    try await storeDirectSubscription(imported, preferredName: name)
                } else {
                    let imported = try await Task.detached(priority: .userInitiated) {
                        try DirectSubscriptionImporter.inlinePayload(from: trimmed)
                    }.value
                    try await storeDirectSubscription(imported, preferredName: name)
                }
            } catch {
                directImportMessage = error.localizedDescription
            }
            directImportBusy = false
        }
    }

    func importSubscriptionFile(name: String) {
        guard !directImportBusy else { return }
        directImportBusy = true
        directImportMessage = ""
        Task {
            do {
                if let imported = try await DirectSubscriptionImporter.chooseClashFile() {
                    try await storeDirectSubscription(imported, preferredName: name)
                }
            } catch {
                directImportMessage = error.localizedDescription
            }
            directImportBusy = false
        }
    }

    func importSubscriptionQRCode(name: String) {
        guard !directImportBusy else { return }
        directImportBusy = true
        directImportMessage = ""
        Task {
            do {
                guard let rawValue = try await QRCodeImporter.chooseAndRead() else {
                    directImportBusy = false
                    return
                }
                let trimmed = rawValue.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmed.lowercased().hasPrefix("weave://lan/") {
                    throw WeaveMacError.message("局域网二维码请在“局域网互传”页面输入发送端 6 位短码")
                } else {
                    let imported = if trimmed.lowercased().hasPrefix("https://") {
                        try await DirectSubscriptionImporter.fetchHTTPS(trimmed, hostResolver: core.subscriptionHostResolver)
                    } else {
                        try await Task.detached(priority: .userInitiated) {
                            try DirectSubscriptionImporter.inlinePayload(from: trimmed)
                        }.value
                    }
                    try await storeDirectSubscription(imported, preferredName: name)
                }
            } catch {
                directImportMessage = error.localizedDescription
            }
            directImportBusy = false
        }
    }

    func resetDirectImportMessage() {
        directImportMessage = ""
    }

    func updateSubscription(
        original: MacSubscription,
        name: String,
        source: String,
        payload: String,
    ) async -> Bool {
        guard !directImportBusy else { return false }
        directImportBusy = true
        defer { directImportBusy = false }
        do {
            try await vault.update(original: original, name: name, source: source, payload: payload)
            directImportMessage = core.state.isActive ? "订阅已更新，重新连接后生效；当前连接保持不变" : "订阅已更新"
            return true
        } catch {
            directImportMessage = error.localizedDescription
            return false
        }
    }

    func refreshSubscription(_ subscription: MacSubscription) {
        guard refreshingSubscriptionID == nil, pendingSubscriptionUpdate == nil else { return }
        guard subscription.source.lowercased().hasPrefix("https://") else {
            directImportMessage = "本地文件订阅不能自动刷新，请在编辑页替换文件内容"
            return
        }
        // The download asks the service to resolve its host, which needs a free request slot.
        cancelNodeTest()
        refreshingSubscriptionID = subscription.id
        Task {
            defer { refreshingSubscriptionID = nil }
            do {
                let imported = try await DirectSubscriptionImporter.fetchHTTPS(subscription.source, hostResolver: core.subscriptionHostResolver)
                try await stageSubscriptionUpdate(subscription, imported: imported)
            } catch {
                directImportMessage = error.localizedDescription
            }
        }
    }

    func stageSubscriptionUpdate(_ original: MacSubscription, imported: ImportedSubscriptionPayload) async throws {
        let prepared = try await Task.detached(priority: .userInitiated) {
            try PendingSubscriptionUpdate(original: original, source: imported.source, payload: imported.payload)
        }.value
        try Task.checkCancellation()
        guard vault.subscriptions.first(where: { $0.id == original.id }) == original else {
            throw WeaveMacError.message("下载期间订阅已被修改，请重新刷新")
        }
        // Compare stored bytes because canonically equivalent Swift strings can encode different credentials.
        if prepared.source.utf8.elementsEqual(original.source.utf8),
           prepared.payload.utf8.elementsEqual(original.payload.utf8) {
            directImportMessage = "订阅内容没有变化"
            return
        }
        pendingSubscriptionUpdate = prepared
        directImportMessage = "更新已下载，请检查变化后保存"
    }

    func applyPendingSubscriptionUpdate() async {
        guard !directImportBusy, let pending = pendingSubscriptionUpdate else { return }
        directImportBusy = true
        defer { directImportBusy = false }
        do {
            try await vault.update(
                original: pending.original, name: pending.original.name, source: pending.source, payload: pending.payload)
            pendingSubscriptionUpdate = nil
            directImportMessage = core.state.isActive ? "更新已保存，重新连接后生效；当前连接保持不变" : "更新已保存"
        } catch {
            pendingSubscriptionUpdate = nil
            directImportMessage = error.localizedDescription
        }
    }

    private func storeDirectSubscription(
        _ imported: ImportedSubscriptionPayload,
        preferredName: String
    ) async throws {
        let trimmedName = preferredName.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = trimmedName.isEmpty ? imported.suggestedName : String(trimmedName.prefix(80))
        try await vault.importTransfer(
            [
                TransferSubscription(
                    name: name,
                    source: imported.source,
                    payload: imported.payload
                ),
            ]
        )
        directImportMessage = L("已安全导入“%@”", name)
        directImportSucceeded = true
    }

    private func decodeTransferResponse(
        _ response: Data,
        key: Data
    ) async throws -> [TransferSubscription] {
        try await Task.detached(priority: .userInitiated) {
            let plaintext = try TransferCodec.open(response, key: key)
            return try TransferCodec.decode(plaintext)
        }.value
    }

    func startExport(host: String? = LocalAddress.privateIPv4(), expirySeconds: TimeInterval = 300) {
        guard !transferBusy else { return }
        guard !vault.subscriptions.isEmpty else {
            exportMessage = "没有可导出的订阅"
            return
        }
        guard let host else {
            exportMessage = "未找到可用的局域网 IPv4 地址"
            return
        }
        stopExport()
        exportMessage = ""
        transferBusy = true
        let items = vault.exportItems()
        exportStartTask = Task {
            defer {
                transferBusy = false
                exportStartTask = nil
            }
            do {
                let material = try await Task.detached(priority: .userInitiated) {
                    var random = [UInt8](repeating: 0, count: 48)
                    guard SecRandomCopyBytes(
                        kSecRandomDefault,
                        random.count,
                        &random
                    ) == errSecSuccess else {
                        throw WeaveMacError.message("无法生成一次性传输密钥")
                    }
                    let key = Data(random.prefix(32))
                    let token = random.suffix(16)
                        .map { String(format: "%02x", $0) }
                        .joined()
                    let plaintext = try TransferCodec.encode(items)
                    return (
                        key,
                        token,
                        try TransferCodec.seal(plaintext, key: key)
                    )
                }.value
                try Task.checkCancellation()
                let server = OneTimeTransferServer(packet: material.2, token: material.1)
                transferServer = server
                let port = try await server.start(host: host, expirySeconds: expirySeconds)
                try Task.checkCancellation()
                if server.canShare {
                    exportLink = TransferLink(host: host, port: port, token: material.1, key: material.0)
                    exportMessage = "等待接收，可使用一次"
                }
                observeExport(server)
            } catch {
                transferServer?.stop()
                transferServer = nil
                if !(error is CancellationError) { exportMessage = error.localizedDescription }
            }
        }
    }

    private func observeExport(_ server: OneTimeTransferServer) {
        Task { [weak self] in
            for await result in server.completion {
                guard let self, self.transferServer === server else { return }
                self.transferServer = nil
                self.exportLink = nil
                self.exportMessage = switch result {
                case .used: "一次性分享已使用，可以重新生成传输码"
                case .expired: "分享已过期，请重新生成传输码"
                case .stopped: "已停止分享，可以重新生成传输码"
                case .interrupted: "分享连接已中断，请重新生成传输码"
                }
            }
        }
    }

    func stopExport() {
        if exportStartTask != nil || transferServer != nil {
            exportMessage = "已停止分享，可以重新生成传输码"
        }
        exportStartTask?.cancel()
        transferServer?.stop()
        transferServer = nil
        exportLink = nil
    }

    func copyTransferLink() {
        guard let exportLink, transferServer?.canShare == true else { return }
        NSPasteboard.general.clearContents()
        exportMessage = NSPasteboard.general.setString(exportLink.string, forType: .string)
            ? "一次性链接已复制" : "剪贴板不可用，请选中链接后再尝试"
    }

    func importFromCurrentLink() {
        let raw = importLink
        let code = importConfirmationCode.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !raw.isEmpty, code.range(of: "^[0-9]{6}$", options: .regularExpression) != nil,
              !transferBusy else {
            transferMessage = "请输入发送设备显示的 6 位确认短码"
            return
        }
        transferBusy = true
        Task {
            do {
                let link = try TransferLink.parse(raw)
                guard code == link.confirmationCode else {
                    throw WeaveMacError.message("短码不匹配：请让发送设备重新显示当前二维码和短码")
                }
                let response = try await LANTransferClient.fetch(link)
                let decoded = try await decodeTransferResponse(response, key: link.key)
                try await vault.importTransfer(decoded)
                importLink = ""
                importConfirmationCode = ""
                transferMessage = L("已安全同步 %@ 个订阅", decoded.count)
            } catch {
                transferMessage = error.localizedDescription
            }
            transferBusy = false
        }
    }

    func importQRCodeImage() {
        Task {
            do {
                if let value = try await QRCodeImporter.chooseAndRead() {
                    importLink = value
                    importConfirmationCode = ""
                    transferMessage = "二维码已读取，请输入发送设备显示的 6 位确认短码"
                }
            } catch {
                transferMessage = error.localizedDescription
            }
        }
    }

    /// Called by the application termination hook so a normal quit cannot leave the
    /// previous system proxy transaction active until the next launch.
    func shutdown() async {
        connectTask?.cancel()
        connectTask = nil
        cancelNodeTest()
        stopExport()
        await core.stop()
    }
}
