import WeaveCoreRuntime
import WeaveCoreBroker
import WeaveImport
import AppKit
import Combine
import CryptoKit
import Foundation
import Security

struct RoutingRemoval: Identifiable, Equatable {
    let id = UUID()
    let name: String
    let before: RoutingSettings
    let after: RoutingSettings
}

/// How the message about an import or update is meant.
enum ImportOutcome { case none, working, done, failed }

struct AccountRequest: Identifiable {
    let id = UUID()
    let fetched: FetchedSubscription
    let name: String
    let options: SubscriptionOptions
}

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
    @Published private(set) var transferMessage = ""
    @Published private(set) var transferFailed = false
    @Published var transferBusy = false
    @Published private(set) var selectedSubscriptionID: UUID?
    @Published private(set) var selectedNodeName: String?
    @Published var tunEnabled: Bool
    @Published var directImportBusy = false
    @Published private(set) var directImportMessage = ""
    @Published private(set) var directImportOutcome = ImportOutcome.none
    var directImportSucceeded: Bool { directImportOutcome == .done }
    @Published var editingSubscriptionID: UUID?
    @Published private(set) var refreshingSubscriptionID: UUID?
    @Published private(set) var subscriptions: [MacSubscription] = []
    @Published private(set) var selectedNodes: [String] = []
    @Published private(set) var nodeCacheLoading = false
    @Published var pendingSubscriptionUpdate: PendingSubscriptionUpdate?
    @Published private(set) var selectionNotice: String?
    @Published private(set) var routing = RoutingSettings()
    @Published private(set) var configOverride = OverrideSettings()
    @Published private(set) var policyPacks: [PolicyPack] = []
    private let overrideStore: SecretStore
    private let policyStore: PolicyStore
    /// The running session could not take a changed setting while it runs.
    @Published private(set) var reconnectNeeded = false
    /// When an automatic backup last found nothing to do.
    var backupCompared: Date?
    private var changes = 0
    private var applyTask: Task<Void, Never>?
    /// A temporary rule ended, so what it let through is closed once the core knows.
    private var closeAfterApply = false
    /// Delay of each tested node by name, for the subscription in `testedSubscriptionID`; zero is no answer.
    @Published private(set) var nodeDelays: [String: UInt32] = [:]
    @Published private(set) var testedSubscriptionID: UUID?
    @Published private(set) var testingNodes = false
    private var nodeTest: Task<Void, Never>?
    @Published private var connectTask: Task<Void, Never>?
    var preparingConnection: Bool { connectTask != nil }
    /// A read-only projection of the private operation lifetime. Status views
    /// do not observe the entire model or hold/cancel the connection task.
    var preparingConnectionPublisher: AnyPublisher<Bool, Never> {
        $connectTask.map { $0 != nil }.removeDuplicates().eraseToAnyPublisher()
    }
    private var pendingRestart: Task<Void, Never>?
    private var wakeCheck: Task<Void, Never>?
    private var shuttingDown = false

    private func cancelRestart() {
        pendingRestart?.cancel()
        pendingRestart = nil
    }

    func wokeUp(now: Date = Date()) {
        wakeCheck?.cancel()
        guard !shuttingDown else { return }
        // A deadline crossed during sleep has priority over a pending recovery.
        if finishScheduledDisconnectIfDue(now: now) { return }
        guard core.state.isConnected else { return }
        let session = core.sessionID
        wakeCheck = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(2)) } catch { return }
            guard let self, !self.shuttingDown, session == self.core.sessionID,
                  self.core.state.isConnected, !self.finishScheduledDisconnectIfDue(now: Date()) else { return }
            await self.core.checkServiceConnection()
            guard !Task.isCancelled, session == self.core.sessionID, self.core.state.isConnected else { return }
            self.core.measureLatency()
        }
    }

    let preferences: AppPreferences
    let updater: AppUpdater
    /// Content that needs an OpenVPN sign-in before it can be read.
    @Published var accountRequest: AccountRequest?
    private var autoUpdate: Task<Void, Never>?
    let ruleStore: RuleSetStore
    let traffic: TrafficStore
    /// When the running session will be ended, if the user set a timer.
    @Published private(set) var disconnectAt: Date?
    private var disconnectTimer: Task<Void, Never>?
    /// The last thing taken off the routing page, while it can still be put back.
    @Published private(set) var removal: RoutingRemoval?
    private var removalTimer: Task<Void, Never>?
    var removalGrace = Duration.seconds(6)
    private var ruleExpiry: Task<Void, Never>?
    private var recentRetries: [Date] = []
    @Published private(set) var refreshingRuleSets: Set<UUID> = []
    @Published var ruleSetMessage = ""
    /// What the last Clash import added or left out.
    @Published var clashImportMessage = ""

    private var readingTransferCode = false
    private var transferServer: OneTimeTransferServer?
    private var exportStartTask: Task<Void, Never>?
    private var nodeCache: [UUID: [String]] = [:]
    private var nodeCachePayloads: [UUID: SHA256.Digest] = [:]
    private var nodeCacheTask: Task<Void, Never>?
    private var cancellables = Set<AnyCancellable>()

    init(vault: SubscriptionVault? = nil, core: MihomoController? = nil, defaults: UserDefaults = .standard,
         ruleStore: RuleSetStore = RuleSetStore(), traffic: TrafficStore? = nil,
         overrideStore: SecretStore = SecretStore(service: "io.weave.client.macos.override"),
         policyStore: PolicyStore = PolicyStore(), preparedOverrideText: String? = nil) {
        self.ruleStore = ruleStore
        self.overrideStore = overrideStore
        self.policyStore = policyStore
        self.traffic = traffic ?? TrafficStore(defaults: defaults)
        preferences = AppPreferences(defaults: defaults)
        updater = AppUpdater(defaults: defaults)
        let saved = defaults.data(forKey: Self.routingKey).flatMap { try? JSONDecoder().decode(RoutingSettings.self, from: $0) }
        _routing = Published(initialValue: saved ?? RoutingSettings())
        self.vault = vault ?? SubscriptionVault(loadNow: false)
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
        self.core.traffic = self.traffic
        self.core.onLocalProxyFailure = { [weak self] in self?.retryAfterFailure() }
        // A session that was up and is now failed ended on its own.
        self.core.$state
            .scan((MacConnectionState.stopped, MacConnectionState.stopped)) { ($0.1, $1) }
            .sink { [weak self] before, after in
                guard before.isConnected, !after.isConnected else { return }
                self?.cancelNodeTest()
                self?.testedSubscriptionID = nil
                self?.nodeDelays = [:]
                if after == .failed { self?.retryAfterFailure() }
            }
            .store(in: &cancellables)
        preferences.objectWillChange
            .sink { [weak self] in self?.objectWillChange.send() }
            .store(in: &cancellables)
        updater.objectWillChange
            .sink { [weak self] in self?.objectWillChange.send() }
            .store(in: &cancellables)
        self.vault.$subscriptions
            .sink { [weak self] values in
                guard let self else { return }
                // Bookkeeping such as the time of a check does not change what a session uses.
                let changed = self.subscriptions.map(Self.sessionContent) != values.map(Self.sessionContent)
                if changed {
                    self.noteChange()
                    self.cancelNodeTest()
                    self.nodeDelays = [:]
                    self.testedSubscriptionID = nil
                }
                self.subscriptions = values
                if self.selectedSubscriptionID == nil, self.selectionNotice == nil, let first = values.first {
                    self.selectSubscription(first.id)
                }
                if changed || self.nodeCacheTask == nil { self.rebuildNodeCache(values) }
            }
            .store(in: &cancellables)
        if self.vault.isLoaded { readOverride(prepared: preparedOverrideText) }
        policyPacks = policyStore.load()
        Task {
            await self.core.recoverSystemProxy()
            // A block can outlive the app, or a release that failed; show it whatever the switch says.
            await self.core.refreshBlocking()
        }
    }

    /// Reads what is kept behind the keychain. The app calls this once its window is up.
    func openLibrary() {
        if !vault.isLoaded {
            vault.load()
            readOverride()
        }
        connectAtLaunchIfNeeded()
    }

    private func readOverride(prepared: String? = nil) {
        // A successful noninteracting startup read (including a genuinely absent
        // item) must be used once, not reread using the ordinary interactive path.
        let raw = prepared ?? overrideStore.read("config")
        configOverride = (try? JSONDecoder().decode(OverrideSettings.self, from: Data(raw.utf8)))
            ?? OverrideSettings()
    }

    private static func sessionContent(_ value: MacSubscription) -> [AnyHashable] {
        [value.id, value.content, value.settings]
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
        // Picking a node takes over from a group used as the default exit.
        if routing.mainGroup != nil { updateRouting { $0.mainGroup = nil } }
        noteChange()
    }

    var selectionIssue: String? {
        if routing.mode != .direct, let id = routing.mainGroup, exitMissing(.group(id)) {
            return L("默认出口的策略组没有可用节点，请重新选择")
        }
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
        } catch { selectionNotice = L("出口选择保存失败：%@", describe(error)) }
    }

    func setTunEnabled(_ enabled: Bool) {
        guard enabled != tunEnabled, !core.state.isActive, !core.hasOwnedSession else { return }
        cancelRestart()
        connectTask?.cancel()
        connectTask = nil
        tunEnabled = enabled
        defaults.set(enabled, forKey: Self.tunEnabledKey)
        // The local proxy cannot work behind the block.
        if !enabled { Task { await releaseBlockIfNeeded() } }
    }

    func setKillSwitch(_ enabled: Bool) {
        guard enabled != preferences.killSwitch else { return }
        preferences.killSwitch = enabled
        if enabled { noteChange() }
        else { Task { await core.releaseBlock() } }
    }

    /// The user wants the network back without the tunnel.
    func releaseBlock() {
        cancelRestart()
        connectTask?.cancel()
        connectTask = nil
        Task {
            await core.stop()
            await core.releaseBlock()
        }
    }

    private func releaseBlockIfNeeded() async {
        if core.blocking || preferences.killSwitch { await core.releaseBlock() }
    }

    func scheduleDisconnect(minutes: Int) {
        disconnectTimer?.cancel()
        disconnectTimer = nil
        disconnectAt = nil
        guard minutes > 0 else { return }
        let end = Date().addingTimeInterval(Double(minutes) * 60)
        disconnectAt = end
        disconnectTimer = Task { [weak self] in
            // Wall clock time, so sleeping the Mac does not postpone it.
            while Date() < end {
                do { try await Task.sleep(for: .seconds(min(30, max(1, end.timeIntervalSinceNow)))) } catch { return }
            }
            guard let self, !Task.isCancelled, self.disconnectAt == end else { return }
            _ = self.finishScheduledDisconnectIfDue(now: Date())
        }
    }

    private func finishScheduledDisconnectIfDue(now: Date) -> Bool {
        guard let end = disconnectAt, end <= now else { return false }
        disconnectTimer?.cancel()
        disconnectTimer = nil
        disconnectAt = nil
        cancelRestart()
        ruleExpiry?.cancel()
        cancelNodeTest()
        connectTask?.cancel()
        connectTask = nil
        Task {
            await core.stop()
            await releaseBlockIfNeeded()
        }
        return true
    }

    private func retryAfterFailure() {
        guard preferences.reconnectOnFailure, !shuttingDown, !finishScheduledDisconnectIfDue(now: Date()) else { return }
        recentRetries.removeAll { Date().timeIntervalSince($0) > 600 }
        // A core that keeps dying is left stopped for the user to look at.
        guard recentRetries.count < 3 else { return }
        recentRetries.append(Date())
        cancelRestart()
        pendingRestart = Task {
            do { try await Task.sleep(for: .seconds(3)) } catch { return }
            guard core.state == .failed, preferences.reconnectOnFailure, !shuttingDown,
                  !finishScheduledDisconnectIfDue(now: Date()) else { return }
            await core.stop()
            guard !Task.isCancelled, core.state == .stopped, preferences.reconnectOnFailure else { return }
            connect()
        }
    }

    /// Only a user's explicit installation action may raise the administrator prompt.
    func installTunAndRetry() async {
        let service = core.serviceManager
        guard !shuttingDown, tunEnabled, !preferences.locked, core.state == .failed,
              !core.hasOwnedSession, !service.busy, !service.blockedBySystem else { return }
        let subscription = selectedSubscriptionID, node = selectedNodeName
        await service.enable()
        guard !shuttingDown, !preferences.locked, tunEnabled, core.state == .failed,
              subscription == selectedSubscriptionID, node == selectedNodeName else { return }
        guard service.status == .enabled, !service.blockedBySystem else {
            core.refuse(service.message)
            return
        }
        connect()
    }

    func toggleConnection() {
        cancelRestart()
        cancelNodeTest()
        if core.hasOwnedSession || core.state == .starting || connectTask != nil {
            scheduleDisconnect(minutes: 0)
            ruleExpiry?.cancel()
            connectTask?.cancel()
            connectTask = nil
            Task {
                await core.stop()
                await releaseBlockIfNeeded()
            }
        } else {
            connect()
        }
    }

    func connect() {
        guard !shuttingDown, !nodeCacheLoading, selectionIssue == nil, connectTask == nil,
              !core.hasOwnedSession, !core.state.isActive else { return }
        reconnectNeeded = false
        cancelNodeTest()
        guard let selected = selectedSubscriptionID, subscriptions.contains(where: { $0.id == selected }) else {
            // The controller explains what is missing.
            start(build: nil, subscriptions: subscriptions)
            return
        }
        let settings = routing, values = subscriptions
        let patch = configOverride, packs = policyPacks
        connectTask = Task {
            do {
                let (usable, build) = try await plan(for: selected)
                guard !Task.isCancelled else { return }
                connectTask = nil
                // The choices changed while the plan was being built.
                guard selected == selectedSubscriptionID, settings == routing, values == subscriptions,
                      patch == configOverride, packs == policyPacks else {
                    connect()
                    return
                }
                start(build: build, subscriptions: usable)
            } catch {
                guard !Task.isCancelled else { return }
                connectTask = nil
                core.refuse(describe(error))
            }
        }
    }

    /// The session the current settings describe.
    private func plan(for selected: UUID) async throws -> ([MacSubscription], RoutingBuild) {
        let settings = routing, values = subscriptions, nodes = nodeCache
        let patch = configOverride, packs = policyPacks, store = ruleStore
        var (usable, build) = try await Task.detached(priority: .userInitiated) {
            let usable = try SubscriptionNodes.forConnection(values, selected: selected)
            var entries: [UUID: [String]] = [:]
            if settings.mode == .rule {
                for set in settings.ruleSets where set.enabled { entries[set.id] = store.load(set.id) }
            }
            return (usable, try RoutingBuilder.build(settings, subscriptions: usable, selected: selected,
                                                     nodes: nodes, catalog: settings.services.isEmpty ? nil : ServiceCatalog.bundled,
                                                     lists: .bundled, ruleEntries: entries,
                                                     configOverride: patch.active,
                                                     policy: PolicyPack.activeRules(packs)))
        }.value
        build.plan.killSwitch = preferences.killSwitch && tunEnabled
        if !tunEnabled { build.plan.tunExclusions = [] }
        return (usable, build)
    }

    private func start(build: RoutingBuild?, subscriptions: [MacSubscription]) {
        closeAfterApply = false
        core.start(
            subscriptions: subscriptions,
            selectedSubscriptionID: selectedSubscriptionID,
            selectedNodeName: selectedNodeName,
            availableNodeNames: selectedNodes,
            preferTun: tunEnabled,
            build: build,
        )
        reloadWhenARuleExpires()
    }

    /// The core keeps the rules it was given, so a temporary rule ends with a reload.
    private func reloadWhenARuleExpires() {
        ruleExpiry?.cancel()
        guard routing.mode == .rule,
              let end = routing.rules.filter({ $0.enabled && !$0.isExpired }).compactMap(\.expires).min() else { return }
        ruleExpiry = Task { [weak self] in
            while Date() < end {
                do { try await Task.sleep(for: .seconds(min(30, max(1, end.timeIntervalSinceNow)))) } catch { return }
            }
            guard let self, !Task.isCancelled, self.core.state.isConnected else { return }
            // An expired rule must not remain active because a new exit became unavailable.
            if self.selectionIssue != nil || self.nodeCacheLoading {
                self.cancelRestart()
                await self.core.stop()
            } else {
                self.closeAfterApply = true
                self.noteChange()
            }
        }
    }

    private(set) var launched = false

    /// Once per launch, after the subscriptions are read and an old system proxy is restored.
    func connectAtLaunchIfNeeded() {
        guard !launched else { return }
        launched = true
        guard preferences.connectAtLaunch, !shuttingDown else { return }
        pendingRestart = Task {
            while nodeCacheLoading || core.state == .stopping {
                do { try await Task.sleep(for: .milliseconds(100)) } catch { return }
            }
            if !Task.isCancelled, preferences.connectAtLaunch, core.state == .stopped { connect() }
        }
    }

    /// Applies changed settings to a running session.
    func reconnect() {
        guard !shuttingDown, core.state.isConnected, !nodeCacheLoading, selectionIssue == nil else { return }
        cancelRestart()
        cancelNodeTest()
        applyTask?.cancel()
        applyTask = nil
        pendingRestart = Task {
            await core.stop()
            guard !Task.isCancelled, core.state == .stopped else { return }
            connect()
        }
    }

    /// Hands changed settings to the running core. Open connections stay on the exit they have.
    private func noteChange() {
        guard core.state.isConnected || core.state == .starting else { return }
        changes += 1
        guard applyTask == nil, !shuttingDown else { return }
        applyTask = Task {
            await applyChanges()
            if !Task.isCancelled { applyTask = nil }
        }
    }

    private func applyChanges() async {
        while !Task.isCancelled {
            let seen = changes
            // Several changes in a row, such as a dragged choice or an import, are applied together.
            do { try await Task.sleep(for: .milliseconds(300)) } catch { return }
            if seen != changes || core.state == .starting || nodeCacheLoading { continue }
            guard core.state.isConnected else { return }
            let applied = await applyOnce()
            guard !Task.isCancelled, core.state.isConnected else { return }
            if seen != changes { continue }
            reconnectNeeded = !applied
            guard closeAfterApply else { return }
            closeAfterApply = false
            if applied { _ = await core.closeConnection(nil, session: core.sessionID) }
            else { reconnect() }
            return
        }
    }

    /// False when something is left that only a new session can take.
    private func applyOnce() async -> Bool {
        guard selectionIssue == nil, let selected = selectedSubscriptionID, let running = core.activeBuild else { return false }
        do {
            let node = selectedNodeName
            var (usable, build) = try await plan(for: selected)
            guard let subscription = usable.first(where: { $0.id == selected }) else { return false }
            // The rest is applied even when one of these three has to wait. Switching the kill switch
            // off has already lifted the block.
            let guarded = !build.plan.killSwitch || (running.plan.killSwitch && core.blocking)
            build.plan.killSwitch = running.plan.killSwitch
            let complete = guarded && build.plan.canReplace(running.plan)
            build.plan.mixedPort = running.plan.mixedPort
            build.plan.tunExclusions = running.plan.tunExclusions
            // A test asks for nodes by the names of the session it began in.
            if build.subscriptions != running.subscriptions { cancelNodeTest() }
            guard await core.reload(provider: subscription.payload, selectedNodeName: node, build: build) else { return false }
            reloadWhenARuleExpires()
            return complete
        } catch { return false }
    }

    func updateRouting(_ change: (inout RoutingSettings) -> Void) {
        var next = routing
        change(&next)
        guard next != routing else { return }
        routing = next
        // Going back would also undo what was just changed.
        if removal != nil { settleRemoval() }
        if let data = try? JSONEncoder().encode(next) { defaults.set(data, forKey: Self.routingKey) }
        noteChange()
    }

    /// Takes something off the routing page at once and keeps the way back open for a moment.
    func removeFromRouting(_ name: String, _ change: (inout RoutingSettings) -> Void) {
        let before = routing
        updateRouting(change)
        guard routing != before else { return }
        let taken = RoutingRemoval(name: name, before: before, after: routing)
        removal = taken
        removalTimer = Task { [weak self, removalGrace] in
            guard (try? await Task.sleep(for: removalGrace)) != nil, let self, self.removal?.id == taken.id else { return }
            self.settleRemoval()
        }
    }

    func undoRemoval() {
        guard let removal, routing == removal.after else { return }
        removalTimer?.cancel()
        self.removal = nil
        updateRouting { $0 = removal.before }
    }

    /// The chance to go back has passed, so what only the removed entry needed goes too.
    private func settleRemoval() {
        guard let taken = removal else { return }
        removalTimer?.cancel()
        removal = nil
        let kept = Set(routing.ruleSets.map(\.id))
        for set in taken.before.ruleSets where !kept.contains(set.id) { ruleStore.remove(set.id) }
    }

    func saveOverride(_ value: OverrideSettings) throws {
        guard value != configOverride else { return }
        try overrideStore.write(String(decoding: try JSONEncoder().encode(value), as: UTF8.self), for: "config")
        let changed = value.active != configOverride.active
        configOverride = value
        if changed { noteChange() }
    }

    func savePolicies(_ packs: [PolicyPack]) throws {
        guard packs != policyPacks else { return }
        try policyStore.save(packs)
        let changed = PolicyPack.activeRules(packs) != PolicyPack.activeRules(policyPacks)
        policyPacks = packs
        if changed { noteChange() }
    }

    /// What importing this file would change. Nothing is stored yet.
    func reviewPolicy(_ text: String) throws -> PolicyPack.Review {
        let pack = try PolicyPack.decode(text)
        let previous = policyPacks.first { $0.id == pack.id }
        guard previous != nil || policyPacks.count < PolicyStore.maxPacks else { throw WeaveMacError.message("策略包数量超过上限") }
        return try PolicyPack.Review(previous: previous, next: pack)
    }

    /// Imports are stored switched off, so a newer version never changes routing by itself.
    func installPolicy(_ review: PolicyPack.Review) throws {
        var next = policyPacks
        var pack = review.next
        pack.active = false
        if let index = next.firstIndex(where: { $0.id == pack.id }) {
            // Reviewed against what is installed now.
            guard next[index] == review.previous else { throw WeaveMacError.message("策略包已经变化，请重新导入") }
            next[index] = pack
        } else {
            next.append(pack)
        }
        try savePolicies(next)
    }

    /// Rules whose exit is gone; their traffic is blocked until the user picks again.
    func exitMissing(_ choice: ExitChoice) -> Bool {
        if case let .group(id) = choice {
            guard let group = routing.groups.first(where: { $0.id == id }) else { return true }
            return !nodeCacheLoading && !group.usable(nodeCache)
        }
        guard let id = choice.subscriptionID else { return false }
        guard subscriptions.contains(where: { $0.id == id }) else { return true }
        if case let .node(_, name) = choice, let names = nodeCache[id] { return !names.contains(name) }
        return false
    }

    func nodes(of subscription: UUID) -> [String] { nodeCache[subscription] ?? [] }
    /// The stored count stands in until the names have been read.
    func nodeCount(of subscription: MacSubscription) -> Int { nodeCache[subscription.id]?.count ?? subscription.nodeCount }

    var allNodes: [UUID: [String]] { nodeCache }

    var mainGroup: CustomGroup? { routing.mainGroup.flatMap { id in routing.groups.first { $0.id == id } } }

    func saveGroup(_ group: CustomGroup) {
        updateRouting { settings in
            if let index = settings.groups.firstIndex(where: { $0.id == group.id }) { settings.groups[index] = group }
            else if settings.groups.count < RoutingPlan.maxGroups { settings.groups.append(group) }
        }
    }

    func removeGroup(_ id: UUID) {
        guard !routing.groupInUse(id), let group = routing.groups.first(where: { $0.id == id }) else { return }
        removeFromRouting(group.name) { $0.groups.removeAll { $0.id == id } }
    }

    func setMainGroup(_ id: UUID?) {
        updateRouting { $0.mainGroup = id }
    }

    /// Downloads the list and only then adds it, so a wrong address never leaves an empty entry.
    func addRuleSet(_ set: RemoteRuleSet) async -> Bool {
        guard routing.ruleSets.count < RoutingPlan.maxRuleSets else {
            ruleSetMessage = L("远程规则集最多 %@ 个", RoutingPlan.maxRuleSets)
            return false
        }
        refreshingRuleSets.insert(set.id)
        defer { refreshingRuleSets.remove(set.id) }
        do {
            var added = set
            added.count = try await downloadRules(set).count
            added.updatedAt = Date()
            updateRouting { $0.ruleSets.append(added) }
            ruleSetMessage = ""
            return true
        } catch {
            ruleSetMessage = describe(error)
            return false
        }
    }

    func refreshRuleSet(_ id: UUID) async {
        guard let set = routing.ruleSets.first(where: { $0.id == id }), !refreshingRuleSets.contains(id) else { return }
        refreshingRuleSets.insert(id)
        defer { refreshingRuleSets.remove(id) }
        do {
            let (count, changed) = try await downloadRules(set)
            updateRouting { settings in
                guard let index = settings.ruleSets.firstIndex(where: { $0.id == id }) else { return }
                settings.ruleSets[index].count = count
                settings.ruleSets[index].updatedAt = Date()
            }
            if changed { noteChange() }
            ruleSetMessage = ""
        } catch {
            ruleSetMessage = "\(set.name)：\(describe(error))"
        }
    }

    /// The downloaded list stays until the removal can no longer be undone.
    func removeRuleSet(_ id: UUID) {
        guard let set = routing.ruleSets.first(where: { $0.id == id }) else { return }
        removeFromRouting(set.name) { $0.ruleSets.removeAll { $0.id == id } }
    }

    func ruleEntries(_ id: UUID) -> [String] { ruleStore.load(id) ?? [] }

    func restoreRuleEntries(_ entries: [String], for id: UUID) throws { try ruleStore.save(entries, for: id) }

    private func downloadRules(_ set: RemoteRuleSet) async throws -> (count: Int, changed: Bool) {
        let fetched = try await DirectSubscriptionImporter.fetch(set.url, hostResolver: core.subscriptionHostResolver)
        let store = ruleStore
        return try await Task.detached(priority: .userInitiated) {
            let entries = try RuleSets.parse(fetched.text, behavior: set.behavior)
            let changed = store.load(set.id) != entries
            if changed { try store.save(entries, for: set.id) }
            return (entries.count, changed)
        }.value
    }

    /// Adds the rules of a Clash configuration as local rules and remote rule sets.
    func importClashRules(_ text: String) async {
        do {
            let imported = try await Task.detached(priority: .userInitiated) { try ClashRules(text) }.value
            var added = 0, skipped = imported.skipped
            updateRouting { settings in
                for rule in imported.rules {
                    let kind = LocalRule.Kind(rawValue: rule.kind) ?? .suffix
                    guard LocalRule.problem(kind, rule.value) == nil, settings.rules.count < 1000 else {
                        skipped += 1
                        continue
                    }
                    if settings.rules.contains(where: { $0.kind == kind && $0.value == rule.value }) { continue }
                    settings.rules.append(LocalRule(kind: kind, value: rule.value, exit: Self.exit(rule.target)))
                    added += 1
                }
            }
            var sets = 0
            for provider in imported.providers where !routing.ruleSets.contains(where: { $0.url == provider.url }) {
                guard let behavior = RuleSets.Behavior(rawValue: provider.behavior) else { skipped += 1; continue }
                if await addRuleSet(RemoteRuleSet(name: provider.name, url: provider.url, behavior: behavior,
                                                  exit: Self.exit(provider.target))) { sets += 1 }
                else { skipped += 1 }
            }
            clashImportMessage = L("已导入 %@ 条规则和 %@ 个规则集，跳过 %@ 条", added, sets, skipped)
        } catch {
            clashImportMessage = describe(error)
        }
    }

    private nonisolated static func exit(_ target: ClashRules.Target) -> ExitChoice {
        switch target {
        case .direct: .direct
        case .reject: .reject
        case .proxy: .main
        }
    }

    /// Whether the running session holds this subscription, so its nodes can be measured.
    func canTest(_ subscription: UUID) -> Bool {
        core.state.isConnected && core.activeBuild?.subscriptions.contains(subscription) == true
    }

    func testNodes(of subscription: UUID, failedOnly: Bool = false) {
        guard canTest(subscription), !testingNodes, let build = core.activeBuild else { return }
        if failedOnly, testedSubscriptionID != subscription { return }
        let names = nodes(of: subscription).filter { !failedOnly || nodeDelays[$0] == 0 }
        guard !names.isEmpty else { return }
        testedSubscriptionID = subscription
        if !failedOnly { nodeDelays = [:] }
        testingNodes = true
        nodeTest = Task {
            var readings = nodeDelays
            var published = ContinuousClock.now
            // Probe one at a time, grouping very fast replies before changing SwiftUI's sort order.
            for name in names {
                guard !Task.isCancelled, canTest(subscription), let proxy = build.coreName(name, in: subscription) else { break }
                let delay = await core.probe(proxy)
                guard !Task.isCancelled else { return }
                if let delay { readings[name] = delay }
                if published.duration(to: .now) >= .milliseconds(150) {
                    nodeDelays = readings
                    published = .now
                }
            }
            guard !Task.isCancelled else { return }
            nodeDelays = readings
            testingNodes = false
            nodeTest = nil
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
                var keys: [UUID: SHA256.Digest] = [:]
                for value in values {
                    if Task.isCancelled { break }
                    let key = Self.cacheKey(value)
                    keys[value.id] = key
                    parsed[value.id] = payloads[value.id] == key ? cached[value.id] : SubscriptionNodes.names(value)
                }
                return (parsed, keys)
            }
            let (parsed, keys) = await withTaskCancellationHandler(operation: { await worker.value }, onCancel: { worker.cancel() })
            guard !Task.isCancelled else { return }
            nodeCache = parsed
            nodeCachePayloads = keys
            selectedNodes = selectedSubscriptionID.flatMap { parsed[$0] } ?? []
            nodeCacheLoading = false
            WindowPresence.returnFreedMemory()
        }
    }

    /// A digest, as the payload itself can be megabytes and is already held by the subscription.
    private nonisolated static func cacheKey(_ value: MacSubscription) -> SHA256.Digest {
        let options = value.settings
        var digest = SHA256()
        // Include alias contents: a rename alone can move a node across a filter.
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let fields = [options.hidden.sorted(), options.hiddenWords, options.aliases.keys.sorted().flatMap { [$0, options.aliases[$0]!] }]
        digest.update(data: (try? encoder.encode(fields)) ?? Data())
        digest.update(data: Data("\(String(describing: options.maxMultiplier))|\(options.mergeDuplicates)\n".utf8))
        SubscriptionPayloadFingerprint.update(&digest, utf8Of: value.payload)
        return digest.finalize()
    }

    func importSubscriptionURL(name: String, rawURL: String, userAgent: String = "") {
        runImport(name: name, userAgent: userAgent) { [core] in
            try await Self.open(rawURL, lanNotice: "局域网链接请在“局域网互传”页面输入发送端 6 位短码",
                                userAgent: userAgent, hostResolver: core.subscriptionHostResolver)
        }
    }

    /// Downloads what an address or another client's import link points to; other text is the content itself.
    private static func open(_ text: String, lanNotice: String, userAgent: String = "",
                             hostResolver: SubscriptionHostResolver?) async throws -> FetchedSubscription {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.lowercased().hasPrefix("weave://lan/") { throw WeaveMacError.message(lanNotice) }
        guard let link = SubscriptionLink.parse(trimmed) else {
            // Without this the address itself would be read as content and called unrecognized.
            if trimmed.range(of: #"^https?://[^\s@]+$"#, options: [.regularExpression, .caseInsensitive]) != nil {
                throw WeaveMacError.message("订阅链接必须是无内嵌凭据的公网 HTTPS 地址")
            }
            return DirectSubscriptionImporter.inline(trimmed)
        }
        var fetched = try await DirectSubscriptionImporter.fetch(link.url, userAgent: userAgent, hostResolver: hostResolver)
        if let name = link.name { fetched.suggestedName = name }
        return fetched
    }

    func importSubscriptionFile(name: String) {
        runImport(name: name) { try await DirectSubscriptionImporter.chooseFile() }
    }

    func importSubscriptionQRCode(name: String) {
        runImport(name: name) { [core] in
            guard let codes = try await QRCodeImporter.chooseAndRead() else { return nil }
            return try await Self.open(QRCodeImporter.subscription(in: codes), lanNotice: "局域网二维码请在“局域网互传”页面输入发送端 6 位短码",
                                       hostResolver: core.subscriptionHostResolver)
        }
    }

    private func runImport(name: String, userAgent: String = "",
                           _ fetch: @escaping @MainActor () async throws -> FetchedSubscription?) {
        guard !directImportBusy else { return }
        guard SubscriptionOptions.validUserAgent(userAgent) else {
            noteImport("User-Agent 只能包含可打印的英文字符", .failed)
            return
        }
        directImportBusy = true
        noteImport("正在导入订阅", .working)
        Task {
            defer { directImportBusy = false }
            do {
                guard let fetched = try await fetch() else {
                    resetDirectImportMessage()
                    return
                }
                var options = SubscriptionOptions()
                options.userAgent = userAgent
                try await store(fetched, preferredName: name, options: options)
            } catch {
                noteImport(describe(error), .failed)
            }
        }
    }

    private func store(_ fetched: FetchedSubscription, preferredName: String, options: SubscriptionOptions) async throws {
        let account = options.account
        let imported: ImportedSubscriptionPayload
        do {
            imported = try await DirectSubscriptionImporter.read(fetched, account: account, core: core.executableURL, complete: false,
                                                                 userAgent: options.userAgent, hostResolver: core.subscriptionHostResolver)
        } catch is OpenVPNAccountNeeded {
            accountRequest = AccountRequest(fetched: fetched, name: preferredName, options: options)
            resetDirectImportMessage()
            return
        }
        let trimmedName = preferredName.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = trimmedName.isEmpty ? imported.suggestedName : String(trimmedName.prefix(80))
        try await vault.add(imported, name: name, options: options)
        noteImport(L("已安全导入“%@”", name) + Self.skippedSummary(imported.skipped), .done)
    }

    static func skippedSummary(_ skipped: [(name: String, reason: String)]) -> String {
        guard !skipped.isEmpty else { return "" }
        let listed = skipped.prefix(4).map { "\($0.name)（\(L($0.reason))）" }.joined(separator: " · ")
        return "\n" + L("跳过 %@ 个节点：%@", skipped.count, listed + (skipped.count > 4 ? " …" : ""))
    }

    func submitAccount(user: String, password: String) {
        guard let request = accountRequest, !directImportBusy else { return }
        accountRequest = nil
        directImportBusy = true
        var options = request.options
        options.account = ProfileAccount(user: user, password: password)
        Task {
            defer { directImportBusy = false }
            do { try await store(request.fetched, preferredName: request.name, options: options) }
            catch { noteImport(describe(error), .failed) }
        }
    }

    func resetDirectImportMessage() { noteImport("", .none) }

    private func noteImport(_ message: String, _ outcome: ImportOutcome) {
        directImportOutcome = outcome
        directImportMessage = message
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
            noteImport(core.state.isActive ? "订阅已更新，新连接会使用新内容；当前连接保持不变" : "订阅已更新", .done)
            return true
        } catch {
            noteImport(describe(error), .failed)
            return false
        }
    }

    func refreshSubscription(_ subscription: MacSubscription) {
        guard refreshingSubscriptionID == nil, pendingSubscriptionUpdate == nil else { return }
        guard subscription.isRemote else {
            noteImport("本地文件订阅不能自动刷新，请在编辑页替换文件内容", .failed)
            return
        }
        // The download asks the service to resolve its host, which needs a free request slot.
        cancelNodeTest()
        refreshingSubscriptionID = subscription.id
        Task {
            defer { refreshingSubscriptionID = nil }
            do {
                let (imported, fetched) = try await download(subscription)
                guard vault.subscriptions.first(where: { $0.id == subscription.id }) == subscription else {
                    throw WeaveMacError.message("下载期间订阅已被修改，请重新刷新")
                }
                try noteCheck(subscription.id, fetched: fetched, note: nil)
                guard let current = vault.subscriptions.first(where: { $0.id == subscription.id }) else { return }
                try await stageSubscriptionUpdate(current, imported: imported)
                noteImport(directImportMessage + Self.skippedSummary(imported.skipped), directImportOutcome)
            } catch {
                noteImport(describe(error), .failed)
            }
        }
    }

    private func download(_ subscription: MacSubscription) async throws -> (ImportedSubscriptionPayload, FetchedSubscription) {
        let options = subscription.settings
        let fetched = try await DirectSubscriptionImporter.fetch(subscription.source, userAgent: options.userAgent,
                                                                 hostResolver: core.subscriptionHostResolver)
        let imported = try await DirectSubscriptionImporter.read(fetched, account: options.account, core: core.executableURL, complete: true,
                                                                 userAgent: options.userAgent, hostResolver: core.subscriptionHostResolver)
        return (imported, fetched)
    }

    private func noteCheck(_ id: UUID, fetched: FetchedSubscription?, note: String?) throws {
        try vault.modify(id) { value in
            value.checkedAt = Date()
            value.updateNote = note
            if let fetched {
                value.usage = fetched.usage
                value.serverHours = fetched.updateHours
            }
        }
    }

    /// Hours between updates for one subscription; zero when it is not updated by itself.
    func updatePeriod(_ subscription: MacSubscription) -> Int {
        guard preferences.updateHours > 0, subscription.isRemote else { return 0 }
        return subscription.settings.updateHours ?? subscription.serverHours ?? preferences.updateHours
    }

    func startAutomaticUpdates() {
        guard autoUpdate == nil else { return }
        updater.start()
        autoUpdate = Task { [weak self] in
            try? await Task.sleep(for: .seconds(30))
            while !Task.isCancelled {
                await self?.updateDueSubscriptions()
                await self?.updateDueRuleSets()
                await self?.backUpIfDue()
                try? await Task.sleep(for: .seconds(600))
            }
        }
    }

    private func updateDueRuleSets() async {
        let hours = preferences.updateHours
        guard hours > 0 else { return }
        for set in routing.ruleSets where set.enabled && Date().timeIntervalSince(set.updatedAt ?? .distantPast) >= Double(hours) * 3600 {
            guard core.state != .starting, core.state != .stopping else { return }
            await refreshRuleSet(set.id)
        }
    }

    /// Applies updates that look ordinary; a suspicious one waits for the user.
    private func updateDueSubscriptions() async {
        for subscription in vault.subscriptions {
            let hours = updatePeriod(subscription)
            guard hours > 0, Date().timeIntervalSince(subscription.checkedAt ?? subscription.updatedAt) >= Double(hours) * 3600,
                  refreshingSubscriptionID == nil, pendingSubscriptionUpdate == nil, !directImportBusy, !testingNodes,
                  core.state != .starting, core.state != .stopping else { continue }
            refreshingSubscriptionID = subscription.id
            defer { refreshingSubscriptionID = nil }
            do {
                let (imported, fetched) = try await download(subscription)
                let pinned = protectedNames(in: subscription.id)
                let refresh = try await Task.detached(priority: .utility) {
                    try AutomaticRefresh(original: subscription, payload: imported.payload, protected: pinned)
                }.value
                guard !Task.isCancelled, let current = vault.subscriptions.first(where: { $0.id == subscription.id }),
                      current == subscription, pendingSubscriptionUpdate == nil,
                      protectedNames(in: current.id) == pinned, updatePeriod(current) > 0 else { continue }
                if let problem = reviewReason(for: current, source: imported.source, rawCount: refresh.count, offered: refresh.offered) {
                    try noteCheck(current.id, fetched: fetched, note: problem)
                    continue
                }
                if refresh.protectedChanged {
                    try noteCheck(current.id, fetched: fetched, note: "已选线路的连接参数有变化，请手动刷新并检查")
                    continue
                }
                try vault.applyAutomatic(refresh, usage: fetched.usage, hours: fetched.updateHours)
            } catch {
                if vault.subscriptions.first(where: { $0.id == subscription.id }) == subscription, !Task.isCancelled {
                    try? noteCheck(subscription.id, fetched: nil, note: describe(error))
                }
            }
        }
    }

    private func protectedNames(in id: UUID) -> Set<String> {
        var result = Set<String>()
        if let fixed = savedSelection.node(for: id) { result.insert(fixed) }
        let routes = routing.apps.map(\.exit) + routing.rules.map(\.exit) + Array(routing.services.values) + routing.ruleSets.map(\.exit)
        for case let .node(subscription, name) in routes where subscription == id { result.insert(name) }
        for group in routing.groups {
            for node in group.pinnedNodes where node.subscription == id { result.insert(node.node) }
        }
        return result
    }

    /// Never let an unattended refresh break a saved exit or retarget a subscription.
    func reviewReason(for value: MacSubscription, source: String, rawCount: Int, offered: [String]) -> String? {
        if !source.utf8.elementsEqual(value.source.utf8) { return "订阅来源有变化，请手动刷新并检查" }
        if let reason = Self.suspicious(old: value.nodeCount, new: rawCount) { return reason }
        let names = Set(offered)
        if names.isEmpty { return "过滤后没有可用节点，请调整这个订阅的过滤设置" }
        if let fixed = savedSelection.node(for: value.id), !names.contains(fixed) {
            return L("固定节点“%@”将不可用，保存后需要重新选择出口。", ClashNodeNames.display(fixed))
        }
        let routes = routing.apps.map(\.exit) + routing.rules.map(\.exit) + Array(routing.services.values) + routing.ruleSets.map(\.exit)
        for case let .node(id, name) in routes where id == value.id && !names.contains(name) {
            return "分流规则指定的节点已不存在，请在分流页重新选择"
        }
        for group in routing.groups {
            for node in group.pinnedNodes where node.subscription == value.id && !names.contains(node.node) {
                return "策略组里的节点已不存在，请重新编辑策略组"
            }
        }
        return nil
    }

    /// Android's rule for holding an update back.
    nonisolated static func suspicious(old: Int, new: Int) -> String? {
        if new == 0 { return "新内容没有节点，未自动应用" }
        if old >= 4, new * 2 < old { return "节点数量骤降，未自动应用" }
        if old >= 4, new > old * 4 { return "节点数量异常增长，未自动应用" }
        return nil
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
           PackedText(prepared.payload) == original.content {
            noteImport("订阅内容没有变化", .done)
            return
        }
        pendingSubscriptionUpdate = prepared
        noteImport("更新已下载，请检查变化后保存", .none)
    }

    func applyPendingSubscriptionUpdate() async {
        guard !directImportBusy, let pending = pendingSubscriptionUpdate else { return }
        directImportBusy = true
        defer { directImportBusy = false }
        do {
            try await vault.update(
                original: pending.original, name: pending.original.name, source: pending.source, payload: pending.payload)
            pendingSubscriptionUpdate = nil
            noteImport(core.state.isActive ? "更新已保存，新连接会使用新内容；当前连接保持不变" : "更新已保存", .done)
        } catch {
            pendingSubscriptionUpdate = nil
            noteImport(describe(error), .failed)
        }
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
            noteTransfer("请输入发送设备显示的 6 位确认短码", failed: true)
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
                noteTransfer(L("已安全同步 %@ 个订阅", decoded.count))
            } catch {
                noteTransfer(error.localizedDescription, failed: true)
            }
            transferBusy = false
        }
    }

    private func noteTransfer(_ message: String, failed: Bool = false) {
        transferMessage = message
        transferFailed = failed
    }

    func importQRCodeImage() {
        guard !readingTransferCode else { return }
        readingTransferCode = true
        Task {
            defer { readingTransferCode = false }
            do {
                if let codes = try await QRCodeImporter.chooseAndRead() {
                    importLink = try QRCodeImporter.transferLink(in: codes)
                    importConfirmationCode = ""
                    noteTransfer("二维码已读取，请输入发送设备显示的 6 位确认短码")
                }
            } catch {
                noteTransfer(error.localizedDescription, failed: true)
            }
        }
    }

    /// Called by the application termination hook so a normal quit cannot leave the
    /// previous system proxy transaction active until the next launch.
    func shutdown() async {
        shuttingDown = true
        cancelRestart()
        wakeCheck?.cancel()
        disconnectTimer?.cancel()
        ruleExpiry?.cancel()
        applyTask?.cancel()
        nodeCacheTask?.cancel()
        connectTask?.cancel()
        connectTask = nil
        autoUpdate?.cancel()
        cancelNodeTest()
        settleRemoval()
        stopExport()
        await core.stop()
        await releaseBlockIfNeeded()
    }
}
