import AppKit
import Combine
import SwiftUI

/// Only the five values that choose the native window's content hierarchy.
/// AppModel, vault details and live connection data remain observed by the
/// actual child views, not a closed/locked shell or its entire page container.
struct ContentPresentation: Equatable {
    let locked: Bool
    let language: WeaveLanguage
    let palette: WeavePalette
    let libraryLoaded: Bool
    let closed: Bool

    enum Phase: Equatable { case locked, opening, closed, main }
    var phase: Phase {
        if locked { return .locked }
        if !libraryLoaded { return .opening }
        if closed { return .closed }
        return .main
    }
}

@MainActor
final class ContentPresentationModel: ObservableObject {
    @Published private(set) var value: ContentPresentation
    private var changes: AnyCancellable?

    init(preferences: AppPreferences, vault: SubscriptionVault, presence: WindowPresence) {
        value = ContentPresentation(locked: preferences.locked, language: preferences.language,
            palette: preferences.palette, libraryLoaded: vault.isLoaded, closed: presence.closed)
        changes = Publishers.CombineLatest4(preferences.$locked, preferences.$language,
                                         preferences.$palette, vault.$isLoaded)
            .combineLatest(presence.$closed)
            .map { state, closed in
                ContentPresentation(locked: state.0, language: state.1, palette: state.2,
                    libraryLoaded: state.3, closed: closed)
            }
            .removeDuplicates()
            .dropFirst()
            .sink { [weak self] next in self?.value = next }
    }
}

struct ContentView: View {
    private let model: AppModel
    @StateObject private var presentation: ContentPresentationModel
    private let navigation: AppNavigation
    private let presence: WindowPresence

    @MainActor init(model: AppModel, navigation: AppNavigation, presence: WindowPresence = .shared) {
        self.model = model
        self.navigation = navigation
        self.presence = presence
        _presentation = StateObject(wrappedValue: ContentPresentationModel(
            preferences: model.preferences, vault: model.vault, presence: presence))
    }

    var body: some View {
        let state = presentation.value
        ZStack {
            // Removed while locked, which also closes any sheet showing subscription contents.
            switch state.phase {
            case .locked:
                LockView()
            case .opening:
                OpeningView()
            case .closed:
                Color.weaveCanvas
            case .main:
                // Rebuilt when the palette or language changes so every colour and label is read again.
                MainView(model: model, navigation: navigation)
                    .id("\(state.palette.rawValue).\(state.language.rawValue)")
            }
        }
        .environment(\.layoutDirection, state.language == .ar ? .rightToLeft : .leftToRight)
        .environment(\.locale, Locale(identifier: state.language.rawValue))
        .background(WeaveWindowChrome(presence: presence))
        .tint(.weaveAccent)
        .frame(minWidth: 900, minHeight: 620)
    }
}

/// Shown while the keychain is read, which can wait on a password prompt from macOS.
private struct OpeningView: View {
    var body: some View {
        VStack(spacing: 16) {
            WeaveIconView(icon: .mark, size: 54)
            Text(L("正在打开订阅库")).font(.system(size: 18, weight: .semibold))
            Text(L("钥匙串用于解锁本机订阅。请先确认请求来自 Weave，再决定是否允许。"))
                .font(.system(size: 13))
                .foregroundStyle(Color.weaveMuted)
                .multilineTextAlignment(.center)
        }
        .padding(32)
        .foregroundStyle(Color.weaveInk)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.weaveCanvas.ignoresSafeArea())
    }
}

private struct LockView: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        VStack(spacing: 16) {
            WeaveIconView(icon: .mark, size: 54)
            Text(L("Weave 已上锁")).font(.system(size: 18, weight: .semibold))
            Button(L("解锁")) { Task { await model.preferences.unlock() } }
                .buttonStyle(.weavePrimary)
                .keyboardShortcut(.defaultAction)
        }
        .foregroundStyle(Color.weaveInk)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.weaveCanvas.ignoresSafeArea())
        // Hiding the app locks it; a password prompt must not pop up from a hidden window.
        .task { if NSApplication.shared.isActive { await model.preferences.unlock() } }
    }
}

/// Subscribe only to changes that can alter the main window's modal presentation.
/// Ordinary connection, traffic and page-level state still go directly to each
/// child view. Do not cache subscription/account payloads in a second owner.
@MainActor
final class MainModalPresentation: ObservableObject {
    @Published private(set) var readyVersion: String?
    private var changes = Set<AnyCancellable>()

    convenience init(model: AppModel) {
        self.init(initialState: model.updater.state,
            pendingChanges: model.$pendingSubscriptionUpdate.dropFirst().map { _ in () }.eraseToAnyPublisher(),
            accountChanges: model.$accountRequest.dropFirst().map { _ in () }.eraseToAnyPublisher(),
            updateStates: model.updater.$state.eraseToAnyPublisher())
    }

    init(initialState: AppUpdater.State, pendingChanges: AnyPublisher<Void, Never>,
         accountChanges: AnyPublisher<Void, Never>, updateStates: AnyPublisher<AppUpdater.State, Never>) {
        readyVersion = Self.version(in: initialState)
        pendingChanges.merge(with: accountChanges).sink { [weak self] in
            self?.objectWillChange.send()
        }.store(in: &changes)
        updateStates.map { Self.version(in: $0) }.removeDuplicates().dropFirst().sink { [weak self] next in
            self?.readyVersion = next
        }.store(in: &changes)
    }

    nonisolated private static func version(in state: AppUpdater.State) -> String? {
        if case let .ready(version) = state { version } else { nil }
    }
}

private struct MainView: View {
    private let model: AppModel
    @StateObject private var modals: MainModalPresentation
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ObservedObject private var navigation: AppNavigation
    @State private var showImporter = false
    @State private var showGuide = false
    @State private var showUpdate = false
    /// Short-lived pages keep their place for 45 seconds of their own absence.
    @State private var residence = PageResidence<MacDestination>(
        pinned: [.connection], interval: .seconds(45))
    /// Outlives the check page, which is retired like the others.
    @StateObject private var diagnostics = DiagnosticsSession()
    @State private var reliefGeneration = 0
    @State private var lastRelievedGeneration = 0

    private var destination: MacDestination { navigation.destination }

    @MainActor init(model: AppModel, navigation: AppNavigation) {
        self.model = model
        self.navigation = navigation
        _modals = StateObject(wrappedValue: MainModalPresentation(model: model))
    }

    var body: some View {
        WeaveShell(destination: $navigation.destination, showUpdate: modals.readyVersion == nil ? nil : { showUpdate = true }) {
            ZStack {
                retainedPage(ConnectionView(model: model, exit: model.core.live.exit, manager: model.core.serviceManager, active: destination == .connection, addSubscription: add,
                                            open: { navigation.destination = $0 },
                                            openConnectionSettings: { navigation.openSettings(.connection) }), for: .connection)
                retainedPage(RoutesView(active: destination == .routes), for: .routes)
                retainedPage(SubscriptionsView(addSubscription: add), for: .subscriptions)
                retainedPage(TransferView(), for: .transfer)
                retainedPage(DiagnosticsView(active: destination == .diagnostics, session: diagnostics), for: .diagnostics)
                retainedPage(SettingsView(active: destination == .settings, tab: $navigation.settingsTab), for: .settings)
            }
        }
        .onChange(of: destination, initial: true) { _, next in
            if !residence.visit(next, at: ContinuousClock().now).isEmpty { reliefGeneration += 1 }
        }
        .task(id: residence.nextDeadline) {
            guard let deadline = residence.nextDeadline,
                  (try? await ContinuousClock().sleep(until: deadline, tolerance: .milliseconds(100))) != nil,
                  !Task.isCancelled else { return }
            // A selection can arrive at the expiry boundary. Admit it before retiring hidden pages.
            if !residence.visit(destination, at: ContinuousClock().now).isEmpty { reliefGeneration += 1 }
        }
        .task(id: reliefGeneration) {
            guard reliefGeneration != lastRelievedGeneration else { return }
            let generation = reliefGeneration
            // Coalesce nearby retirements; never run memory relief from a cancelled task.
            guard (try? await Task.sleep(for: .seconds(1))) != nil,
                  !Task.isCancelled, generation == reliefGeneration else { return }
            lastRelievedGeneration = generation
            WindowPresence.returnFreedMemory()
        }
        .safeAreaInset(edge: .top, spacing: 0) { MainNotices() }
        .sheet(isPresented: $showGuide) {
            PermissionGuide().environmentObject(model)
        }
        .onAppear {
            guard !model.preferences.permissionGuideShown else { return }
            model.preferences.permissionGuideShown = true
            showGuide = true
        }
        .sheet(item: Binding(get: { model.pendingSubscriptionUpdate }, set: { model.pendingSubscriptionUpdate = $0 })) { pending in
            SubscriptionUpdatePreview(pending: pending).environmentObject(model)
        }
        .sheet(isPresented: $showImporter) {
            DirectSubscriptionImportSheet().environmentObject(model)
        }
        .sheet(item: Binding(get: { showImporter ? nil : model.accountRequest }, set: { model.accountRequest = $0 })) { _ in
            ProfileAccountSheet().environmentObject(model)
        }
        .sheet(isPresented: $showUpdate) {
            UpdateSheet(version: modals.readyVersion ?? "") { model.updater.installAndRestart() }
        }
    }

    private func add() {
        model.resetDirectImportMessage()
        showImporter = true
    }

    @ViewBuilder private func retainedPage<Content: View>(
        _ content: @autoclosure () -> Content,
        for item: MacDestination
    ) -> some View {
        if destination == item || residence.opened.contains(item) {
            content()
                // The painted themes draw their picture once behind every page.
                .background(WeavePalette.current.art == nil ? Color.weaveCanvas : .clear)
                .environment(\.weavePage, item)
                .environment(\.pageShown, destination == item)
                // Only the opacity moves, so a page never slides or resizes into place.
                .animation(reduceMotion ? nil : .easeOut(duration: 0.16)) { $0.opacity(destination == item ? 1 : 0) }
                .allowsHitTesting(destination == item)
                .disabled(destination != item)
                .accessibilityHidden(destination != item)
                .zIndex(destination == item ? 1 : 0)
        }
    }
}

/// Notice state can change without rebuilding the page graph above it.
private struct MainNotices: View {
    @EnvironmentObject private var vault: SubscriptionVault
    @EnvironmentObject private var model: AppModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var blocked: Bool { model.core.blocking && (model.core.state == .stopped || model.core.state == .failed) }
    private var stale: Bool { model.reconnectNeeded && model.core.state.isConnected }

    var body: some View {
        VStack(spacing: 0) {
            if let error = vault.lastError {
                NoticeBar(symbol: "exclamationmark.lock", text: L(error), failed: true) { EmptyView() }
            }
            if let notice = model.selectionIssue ?? model.selectionNotice {
                NoticeBar(symbol: "exclamationmark.triangle", text: L(notice)) { EmptyView() }
            }
            if let issue = model.updater.installationIssue {
                NoticeBar(symbol: "arrow.triangle.2.circlepath", text: issue) {
                    Button(L("检查更新")) { Task { await model.updater.check() } }
                    WeaveIconButton(symbol: "xmark", label: "关闭") { model.updater.dismissInstallationIssue() }
                }
            }
            if model.tunEnabled { ServiceBlockedNotice(manager: model.core.serviceManager) }
            if blocked {
                NoticeBar(symbol: "shield", text: L("断网保护生效中：除本地网络外已暂停联网")) {
                    Button(L("解除")) { model.releaseBlock() }.buttonStyle(.weavePrimary)
                }
            }
            if stale {
                NoticeBar(symbol: "arrow.clockwise", text: L("设置已改动，重新连接后生效")) {
                    Button(L("重新连接")) { model.reconnect() }.buttonStyle(.weavePrimary)
                        .disabled(model.nodeCacheLoading || model.selectionIssue != nil)
                }
            }
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.28),
                   value: [vault.lastError != nil, (model.selectionIssue ?? model.selectionNotice) != nil,
                           model.updater.installationIssue != nil, blocked, stale])
    }
}

/// Something that needs attention, above every page.
struct NoticeBar<Actions: View>: View {
    let symbol: String
    let text: String
    var failed = false
    @ViewBuilder var actions: () -> Actions

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: symbol).foregroundStyle(failed ? Color.weaveError : .weaveAccent)
            Text(text).font(.system(size: 13)).fixedSize(horizontal: false, vertical: true)
            actions()
        }
        .foregroundStyle(Color.weaveInk)
        .buttonStyle(.weaveSoft)
        .frame(minHeight: 34)
        .padding(.vertical, 6)
        .padding(.horizontal, 16)
        .weaveRaised(radius: 23)
        .padding(.top, 8)
        .padding(.horizontal, 24)
        .frame(maxWidth: .infinity)
        .transition(.move(edge: .top).combined(with: .opacity))
    }
}

/// Home's actual model dependencies. Keep the original model as the reader
/// and action authority. Retain only the rendered library summary, not a
/// second subscription payload snapshot. Relevant events stay synchronous.
@MainActor
final class HomeModelObservation: ObservableObject {
    let model: AppModel
    @Published private(set) var library: HomeLibraryPresentation
    private var changes: AnyCancellable?
    private var libraryChanges: Set<AnyCancellable> = []

    init(model: AppModel) {
        self.model = model
        library = HomeLibraryPresentation(model.subscriptions, selectedID: model.selectedSubscriptionID)
        func changed<P: Publisher>(_ values: P) -> AnyPublisher<Void, Never> where P.Failure == Never {
            values.dropFirst().map { _ in () }.eraseToAnyPublisher()
        }
        let inputs: [AnyPublisher<Void, Never>] = [
            changed(model.$selectedNodeName), changed(model.$selectedNodes),
            changed(model.$tunEnabled), changed(model.$nodeCacheLoading),
            changed(model.$routing), changed(model.preparingConnectionPublisher),
            changed(model.preferences.$locked),
            // The core publisher has no initial replay. Preserve the first
            // real state/message/session change, not just later ones.
            model.core.objectWillChange.eraseToAnyPublisher()
        ]
        changes = Publishers.MergeMany(inputs).sink { [weak self] _ in self?.objectWillChange.send() }

        // Published sends its value before storage is updated. Consume the
        // delivered value directly; avoid CombineLatest storing an entire
        // raw subscription array merely to join it with the selected ID.
        model.$subscriptions.dropFirst().sink { [weak self] subscriptions in
            guard let self else { return }
            self.updateLibrary(subscriptions, selectedID: self.library.selectedSubscriptionID)
        }.store(in: &libraryChanges)
        model.$selectedSubscriptionID.dropFirst().sink { [weak self] selectedID in
            guard let self else { return }
            self.updateLibrary(self.model.subscriptions, selectedID: selectedID)
        }.store(in: &libraryChanges)
    }

    private func updateLibrary(_ subscriptions: [MacSubscription], selectedID: UUID?) {
        let next = HomeLibraryPresentation(subscriptions, selectedID: selectedID)
        if next != library {
            // @Published emits the original will-change event for this delivery.
            library = next
        } else {
            // A same-summary subscription update may change model-owned node
            // content, cache state or action authority. Do not suppress the
            // original synchronous Home invalidation for that publication.
            objectWillChange.send()
        }
    }
}

private struct ConnectionView: View {
    @StateObject private var observation: HomeModelObservation
    @ObservedObject var exit: LiveMeter.ExitStatus
    @ObservedObject var manager: CoreServiceManager
    @ObservedObject private var presence = WindowPresence.shared
    let active: Bool
    let addSubscription: @MainActor () -> Void
    let open: @MainActor (MacDestination) -> Void
    let openConnectionSettings: @MainActor () -> Void

    @MainActor init(model: AppModel, exit: LiveMeter.ExitStatus, manager: CoreServiceManager,
                    active: Bool, addSubscription: @escaping @MainActor () -> Void,
                    open: @escaping @MainActor (MacDestination) -> Void,
                    openConnectionSettings: @escaping @MainActor () -> Void) {
        _observation = StateObject(wrappedValue: HomeModelObservation(model: model))
        _exit = ObservedObject(wrappedValue: exit)
        _manager = ObservedObject(wrappedValue: manager)
        self.active = active
        self.addSubscription = addSubscription
        self.open = open
        self.openConnectionSettings = openConnectionSettings
    }

    var body: some View {
        let model = observation.model
        let core = model.core
        let live = core.live
        let presentation = model.connectionPresentation(latency: exit.latency)
        HomeScreen(display: HomeDisplay(
            state: presentation.state, message: model.preparingConnection ? "正在连接" : core.message, since: core.connectedSince,
            reading: active && presence.visible ? LiveReading(latency: exit.latency) : live.reading,
            library: observation.library,
            nodes: model.selectedNodes, selectedNode: model.selectedNodeName, useTun: model.tunEnabled,
            canStop: presentation.canStop, canToggle: presentation.canToggle, disabledReason: presentation.disabledReason, coreAvailable: core.coreAvailable,
            needsService: model.tunEnabled && (manager.status != .enabled || manager.blockedBySystem),
            updatingService: manager.status == .outdated,
            canInstallService: manager.identityValid && !manager.blockedBySystem && !manager.busy && !core.hasOwnedSession,
            mode: model.routing.mode, groups: model.routing.groups, mainGroup: model.routing.mainGroup
        ), actions: HomeActions(
            toggle: model.toggleConnection, selectSubscription: { model.selectSubscription($0) },
            selectNode: { model.selectNode($0) }, selectGroup: { model.setMainGroup($0) }, setTun: { model.setTunEnabled($0) },
            setMode: { mode in model.updateRouting { $0.mode = mode } }, measure: { model.core.measureLatency() },
            installService: { Task { await model.installTunAndRetry() } },
            addSubscription: addSubscription, open: open, openConnectionSettings: openConnectionSettings
        ), active: active && presence.visible, live: active && presence.visible ? live : nil)
        .onChange(of: active && presence.visible, initial: true) { _, watching in live.watch(.home, watching) }
        .onDisappear { live.watch(.home, false) }
    }
}

/// The downloaded version, and the one step left.
struct UpdateSheet: View {
    @Environment(\.dismiss) private var dismiss
    let version: String
    let install: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            WeaveMoment(stage: .woven, title: L("新版已备好"), detail: L("%@，签名已校验", version), height: 170) {
                Button(L("重启并更新"), action: install).buttonStyle(.weaveLarge).keyboardShortcut(.defaultAction)
            }
            Button(L("以后再说")) { dismiss() }.buttonStyle(.weaveSoft).keyboardShortcut(.cancelAction)
        }
        .padding(28)
        .frame(width: 440)
        .background(Color.weavePaper)
    }
}

private struct SubscriptionUpdatePreview: View {
    @EnvironmentObject private var model: AppModel
    let pending: PendingSubscriptionUpdate

    var body: some View {
        SheetFrame(title: "检查订阅更新", width: 520) {
            VStack(alignment: .leading, spacing: 4) {
                Text(pending.original.name).font(.system(size: 15, weight: .semibold))
                Text(L("%@ → %@ 个节点 · 新增 %@ · 移除 %@", pending.original.nodeCount, pending.nodes.count, pending.added.count, pending.removed.count))
                    .font(.system(size: 13)).foregroundStyle(Color.weaveMuted)
            }
            if let fixed = model.selectedNodeName, model.selectedSubscriptionID == pending.id, !pending.nodes.contains(fixed) {
                SheetNote(text: L("固定节点“%@”将不可用，保存后需要重新选择出口。", ClashNodeNames.display(fixed)), failed: true)
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 6) {
                    ForEach(pending.added, id: \.self) { change("plus", $0, .weaveGood) }
                    ForEach(pending.removed, id: \.self) { change("minus", $0, .weaveError) }
                    if pending.added.isEmpty && pending.removed.isEmpty { Text(L("节点名称未变，连接参数可能更新。")) }
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxHeight: 220)
            .background(Color.weaveHover, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            HStack {
                SheetNote(text: L("保存后新连接会使用新内容；当前连接保持不变。"))
                Spacer()
                Button(L("保存更新")) { Task { await model.applyPendingSubscriptionUpdate() } }
                    .buttonStyle(.weavePrimary)
                    .disabled(model.directImportBusy)
                    .keyboardShortcut(.defaultAction)
            }
        }
        .foregroundStyle(Color.weaveInk)
    }

    private func change(_ symbol: String, _ name: String, _ color: Color) -> some View {
        HStack(spacing: 8) {
            Image(systemName: symbol).font(.system(size: 10, weight: .bold)).foregroundStyle(color)
            Text(ClashNodeNames.display(name)).font(.system(size: 13)).lineLimit(1)
        }
    }
}

struct SubscriptionEditorSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var model: AppModel
    let subscription: MacSubscription
    @State private var name: String
    @State private var source: String
    @State private var payload: String
    @State private var message = ""

    init(subscription: MacSubscription) {
        self.subscription = subscription
        _name = State(initialValue: subscription.name)
        _source = State(initialValue: subscription.source)
        _payload = State(initialValue: subscription.payload)
    }

    var body: some View {
        SheetFrame(title: "编辑订阅", width: 680) {
            SheetField(prompt: L("订阅名称"), text: $name)
            SheetField(prompt: L("HTTPS 来源（可选）"), text: $source, monospaced: true)
            TextEditor(text: $payload)
                .font(.system(size: 12, design: .monospaced))
                .scrollContentBackground(.hidden)
                .padding(8)
                .frame(height: 320)
                .background(Color.weaveHover, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            HStack {
                SheetNote(text: L(message.isEmpty ? "保存前会再次剥离 Clash 控制面字段并校验节点" : message),
                          failed: !message.isEmpty)
                Spacer()
                Button(L("保存")) {
                    Task {
                        let saved = await model.updateSubscription(
                            original: subscription, name: name, source: source, payload: payload)
                        message = model.directImportMessage
                        if saved { dismiss() }
                    }
                }
                .buttonStyle(.weavePrimary)
                .keyboardShortcut("s", modifiers: .command)
                .disabled(model.directImportBusy)
            }
        }
    }
}

struct DirectSubscriptionImportSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var subscriptionName = ""
    @State private var subscriptionLink = ""
    @State private var userAgent = ""
    @State private var namesAgent = false

    private var trimmedLink: String {
        subscriptionLink.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var body: some View {
        SheetFrame(title: "添加订阅", width: 480, busy: model.directImportBusy) {
            SheetField(prompt: L("粘贴链接或配置内容"), text: $subscriptionLink, monospaced: !subscriptionLink.isEmpty)
            SheetField(prompt: L("名称，可留空"), text: $subscriptionName)
            HStack(spacing: 12) {
                option("qrcode.viewfinder", "二维码图片") { model.importSubscriptionQRCode(name: subscriptionName) }
                option("doc.badge.plus", "配置文件") { model.importSubscriptionFile(name: subscriptionName) }
                    .help("Clash · sing-box · Xray · WireGuard · OpenVPN")
            }
            .disabled(model.directImportBusy)
            if namesAgent {
                SheetField(prompt: L("User-Agent（可选，仅链接订阅）"), text: $userAgent)
            }
            HStack(alignment: .center, spacing: 10) {
                if model.directImportBusy { ProgressView().controlSize(.small) }
                if model.directImportMessage.isEmpty {
                    SheetNote(text: L("导入前会校验节点"))
                } else {
                    SheetNote(text: L(model.directImportMessage), failed: model.directImportOutcome == .failed,
                              done: model.directImportSucceeded)
                }
                Spacer(minLength: 8)
                if !namesAgent { Button("User-Agent") { namesAgent = true } }
                Button(L("导入"), action: load)
                    .buttonStyle(.weavePrimary)
                    .keyboardShortcut(.defaultAction)
                    .disabled(trimmedLink.isEmpty || model.directImportBusy)
            }
        }
        .sheet(item: $model.accountRequest) { _ in
            ProfileAccountSheet().environmentObject(model)
        }
        // Done is done: the tick shows for a moment and the new card is behind the sheet. What was
        // skipped has to be read first.
        .task(id: model.directImportSucceeded) {
            guard model.directImportSucceeded else { return }
            subscriptionLink = ""
            subscriptionName = ""
            guard !model.directImportMessage.contains("\n"), (try? await Task.sleep(for: .seconds(0.9))) != nil,
                  model.directImportSucceeded, subscriptionLink.isEmpty else { return }
            dismiss()
        }
    }

    private func load() {
        guard !trimmedLink.isEmpty, !model.directImportBusy else { return }
        model.importSubscriptionURL(name: subscriptionName, rawURL: subscriptionLink,
                                    userAgent: userAgent.trimmingCharacters(in: .whitespaces))
    }

    private func option(_ symbol: String, _ title: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                Image(systemName: symbol).font(.system(size: 17, weight: .light)).foregroundStyle(Color.weaveAccent)
                Text(L(title)).font(.system(size: 13, weight: .medium)).foregroundStyle(Color.weaveInk)
            }
            .frame(maxWidth: .infinity)
            .frame(height: 58)
            .weaveHover(radius: 12, resting: .weaveHover)
            .contentShape(Rectangle())
        }
        .buttonStyle(WeaveTapFeedback())
    }
}
