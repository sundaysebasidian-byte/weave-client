import SwiftUI

/// The Home graph needs display labels, counts and the selected subscription's
/// aliases, not the subscription library's raw/previous payload, source or
/// account settings. Keep the model as the action authority.
struct HomeSubscriptionSummary: Identifiable, Equatable {
    let id: UUID
    let name: String
    let nodeCount: Int

    init(_ subscription: MacSubscription) {
        id = subscription.id
        name = subscription.name
        nodeCount = subscription.nodeCount
    }
}

struct HomeLibraryPresentation: Equatable {
    let subscriptions: [HomeSubscriptionSummary]
    let selectedSubscriptionID: UUID?
    let selectedAliases: [String: String]

    init(_ subscriptions: [MacSubscription] = [], selectedID: UUID? = nil) {
        self.subscriptions = subscriptions.map(HomeSubscriptionSummary.init)
        self.selectedSubscriptionID = selectedID
        self.selectedAliases = subscriptions.first { $0.id == selectedID }?.options?.aliases ?? [:]
    }

    var subscription: HomeSubscriptionSummary? { subscriptions.first { $0.id == selectedSubscriptionID } }

    func label(_ node: String) -> String { HomeNodeSearch.label(node, aliases: selectedAliases) }

    func matchingNodes(_ names: [String], query: String) -> [String] {
        HomeNodeSearch.matching(names, aliases: selectedAliases, query: query)
    }
}

/// Everything the home screen shows, so it can be drawn for any state.
struct HomeDisplay: Equatable {
    var state = MacConnectionState.stopped
    var message = ""
    var since: Date?
    var reading = LiveReading()
    var library = HomeLibraryPresentation()
    var nodes: [String] = []
    var selectedNode: String?
    var useTun = true
    var canStop = false
    var canToggle = false
    var disabledReason: String? = nil
    var coreAvailable = true
    var needsService = false
    var updatingService = false
    var canInstallService = false
    var mode = RoutingSettings.Mode.rule
    var groups: [CustomGroup] = []
    var mainGroup: UUID?

    var groupName: String? { mainGroup.flatMap { id in groups.first { $0.id == id }?.name } }

    var subscriptions: [HomeSubscriptionSummary] { library.subscriptions }
    var selectedSubscriptionID: UUID? { library.selectedSubscriptionID }
    var subscription: HomeSubscriptionSummary? { library.subscription }
    var unreachable: Bool { state.isConnected && reading.latency == .failed }

    var headline: String { ConnectionPresentation.headline(state: state, latency: reading.latency) }
    var connectionNote: String? { ConnectionPresentation.note(state: state, latency: reading.latency) }

    var stage: WeaveStage {
        switch state {
        case .stopped, .stopping: .idle
        case .starting: .weaving
        case .tun, .localProxy: .woven
        case .failed: .frayed
        }
    }

    static func rate(_ bytes: Int) -> String {
        switch bytes {
        case ..<1024: "\(bytes) B/s"
        case ..<1_048_576: "\(bytes / 1024) KB/s"
        default: String(format: "%.1f MB/s", Double(bytes) / 1_048_576)
        }
    }

    static func duration(_ seconds: TimeInterval) -> String {
        let total = max(0, Int(seconds))
        return String(format: "%02d:%02d:%02d", total / 3600, total / 60 % 60, total % 60)
    }
}

struct HomeActions {
    var toggle: @MainActor () -> Void = {}
    var selectSubscription: @MainActor (UUID?) -> Void = { _ in }
    var selectNode: @MainActor (String?) -> Void = { _ in }
    var selectGroup: @MainActor (UUID) -> Void = { _ in }
    var setTun: @MainActor (Bool) -> Void = { _ in }
    var setMode: @MainActor (RoutingSettings.Mode) -> Void = { _ in }
    var measure: @MainActor () -> Void = {}
    var installService: @MainActor () -> Void = {}
    var addSubscription: @MainActor () -> Void = {}
    var open: @MainActor (MacDestination) -> Void = { _ in }
    var openConnectionSettings: @MainActor () -> Void = {}
}

struct HomeScreen: View {
    let display: HomeDisplay
    var actions = HomeActions()
    var active = true
    var live: LiveMeter?
    @State private var choosingExit = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(spacing: 0) {
            HStack(alignment: .top) {
                status
                Spacer(minLength: 16)
                more
            }
            .padding(.leading, 40)
            .padding(.trailing, 24)

            Button(action: actions.measure) {
                WeaveStrands(stage: display.stage, parted: display.unreachable, active: active, traffic: {
                    let reading = live?.reading ?? display.reading
                    return min(10_485_760, max(0, reading.upload)) + min(10_485_760, max(0, reading.download))
                })
                .equatable()
                .frame(maxWidth: .infinity, minHeight: 150, maxHeight: 280)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(!display.state.isConnected)
            .accessibilityLabel(L("重新检测延迟"))
            .accessibilityValue(L(display.headline))
            .accessibilityHidden(!display.state.isConnected)
            .help(L("重新检测延迟"))
            .padding(.top, 8)
            // The stroke leaves the lower part of its frame empty, where its readings belong.
            .padding(.bottom, display.state.isConnected ? -44 : 8)

            // The readings hang from the stroke: what comes in, the knot, what goes out.
            if display.state.isConnected {
                metrics.padding(.horizontal, 52)
                    .transition(.opacity)
            }

            Spacer(minLength: 12)
            capsule.frame(maxWidth: 600).padding(.horizontal, 28)
        }
        .padding(.top, 4)
        .padding(.bottom, 24)
        .animation(reduceMotion ? nil : .easeOut(duration: 0.3), value: display.state)
    }

    private var painted: Bool { WeavePalette.current.art != nil }

    private var status: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(L(display.headline))
                .font(.custom("Songti SC", size: 46).weight(.bold))
                .contentTransition(.opacity)
                .foregroundStyle(display.state == .failed && !painted ? Color.weaveError : .weaveCanvasInk)
                .accessibilityAddTraits(.isHeader)
                .accessibilityValue(L(display.connectionNote ?? display.state.rawValue))
                .lineLimit(2)
                .minimumScaleFactor(0.78)
            detail
                .font(.system(size: 15))
                .foregroundStyle(painted ? Color.weaveCanvasInk : (display.state == .failed || display.unreachable) ? .weaveError : .weaveMuted)
                .lineLimit(3)
                .help(L(display.connectionNote ?? display.disabledReason ?? display.message))
                .frame(maxWidth: 520, alignment: .leading)
            if display.needsService, display.state == .failed {
                if display.canInstallService {
                    Button(L(display.updatingService ? "更新 TUN 服务" : "安装 TUN 服务"), action: actions.installService)
                        .buttonStyle(.weavePrimary)
                } else {
                    Button(L("设置"), action: actions.openConnectionSettings).buttonStyle(.weaveSoft).environment(\.onPainting, true)
                }
            }
        }
    }

    @ViewBuilder private var detail: some View {
        if let note = display.connectionNote {
            Text(L(note))
        } else if display.state.isConnected, let since = display.since {
            if !active {
                Text(HomeDisplay.duration(Date().timeIntervalSince(since))).monospacedDigit()
            } else {
                TimelineView(.periodic(from: since, by: 1)) { timeline in
                    Text(HomeDisplay.duration(timeline.date.timeIntervalSince(since))).monospacedDigit()
                }
            }
        } else if display.state == .stopped, let reason = display.disabledReason {
            Text(L(reason))
        } else if display.state == .stopped, display.message == "尚未连接" {
            Text(L(!display.coreAvailable ? "内核不可用" : display.subscriptions.isEmpty ? "还没有订阅" : "准备就绪"))
        } else {
            Text(L(display.message))
        }
    }

    private var more: some View {
        Menu {
            Button(L("重新检测延迟"), action: actions.measure).disabled(!display.state.isConnected)
            Button(L("添加订阅"), action: actions.addSubscription)
            Divider()
            Button(L("网络与隐私检测")) { actions.open(.diagnostics) }
            Button(L("设置")) { actions.open(.settings) }
        } label: {
            Image(systemName: "ellipsis").font(.system(size: 14, weight: .bold))
                .frame(width: 34, height: 34)
                .weaveHover(radius: 10, resting: .weavePaper)
                .contentShape(Rectangle())
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .menuIndicator(.hidden)
        .foregroundStyle(Color.weaveInk)
        .fixedSize()
        .accessibilityLabel(L("连接操作"))
    }

    @ViewBuilder private var metrics: some View {
        if let live {
            LiveHomeMetrics(live: live, measure: actions.measure)
        } else {
            HomeMetrics(reading: display.reading, measure: actions.measure)
        }
    }

    private var capsule: some View {
        HStack(spacing: 8) {
            Button {
                if display.subscriptions.isEmpty { actions.addSubscription() } else { choosingExit = true }
            } label: { exit }
            .buttonStyle(WeaveTapFeedback())
            .popover(isPresented: $choosingExit, arrowEdge: .top) {
                ExitPopover(display: display, actions: actions)
            }
            routing
            mode
            power
        }
        .padding(6)
        .weaveRaised(radius: 38)
    }

    private var exit: some View {
        let name = display.groupName ?? display.selectedNode.map { display.library.label($0) }
        let monogram = name.flatMap(ExitMonogram.of)
        return HStack(spacing: 8) {
            ZStack {
                Circle().fill(Color.weavePrimaryContainer)
                if display.subscriptions.isEmpty {
                    Image(systemName: "plus").font(.system(size: 17, weight: .semibold))
                } else if let monogram {
                    Text(monogram).font(.system(size: 15, weight: .semibold)).tracking(0.6)
                } else {
                    Image(systemName: "point.topleft.down.to.point.bottomright.curvepath").font(.system(size: 17))
                }
            }
            .foregroundStyle(Color.weaveInk)
            .frame(width: 46, height: 46)
            VStack(alignment: .leading, spacing: 1) {
                Text(display.subscriptions.isEmpty ? L("添加订阅") : name ?? L("自动选择"))
                    .font(.system(size: 15, weight: .medium))
                    .foregroundStyle(Color.weaveInk)
                Text(display.subscriptions.isEmpty ? L("链接、二维码或配置文件")
                     : display.groupName != nil ? L("我的策略组")
                     : display.subscription.map { "\($0.name) · \(L("%@ 个节点", $0.nodeCount))" } ?? L("请选择订阅"))
                    .font(.system(size: 12))
                    .foregroundStyle(Color.weaveMuted)
            }
            .lineLimit(1)
            .contentTransition(.opacity)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.2), value: name)
            Spacer(minLength: 0)
        }
        .padding(.leading, 9)
        .padding(.vertical, 9)
        .weaveHover(radius: 32)
        .contentShape(Rectangle())
        .accessibilityLabel(L(display.subscriptions.isEmpty ? "添加订阅" : "选择节点"))
        .accessibilityValue(name ?? display.subscription.map { $0.name } ?? "")
    }

    private var routing: some View {
        Menu {
            ForEach(RoutingSettings.Mode.allCases, id: \.self) { value in
                Toggle(L(value.title), isOn: Binding(get: { display.mode == value }, set: { _ in actions.setMode(value) }))
            }
        } label: {
            Text(L(display.mode.title)).font(.system(size: 13, weight: .medium))
                .padding(.horizontal, 13)
                .frame(height: 34)
                .weaveHover(radius: 17, resting: .weaveSurfaceVariant)
                .contentShape(Capsule())
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .foregroundStyle(Color.weaveInk)
        .menuIndicator(.hidden)
        .fixedSize()
        .help(L("分流模式"))
    }

    private var mode: some View {
        Menu {
            Toggle(L("全设备 TUN"), isOn: Binding(get: { display.useTun }, set: { _ in actions.setTun(true) }))
            Toggle(L("系统代理"), isOn: Binding(get: { !display.useTun }, set: { _ in actions.setTun(false) }))
        } label: {
            Text(display.useTun ? "TUN" : L("系统代理")).font(.system(size: 13, weight: .medium))
                .padding(.horizontal, 13)
                .frame(height: 34)
                .weaveHover(radius: 17, resting: .weaveSurfaceVariant)
                .contentShape(Capsule())
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .foregroundStyle(Color.weaveInk)
        .menuIndicator(.hidden)
        .fixedSize()
        .disabled(display.state.isActive)
        .help(L(display.state.isActive ? "断开后可切换" : "接管方式"))
    }

    var power: some View {
        Button(action: actions.toggle) {
            Image(systemName: display.state == .starting ? "xmark" : display.canStop ? "stop.fill" : "power")
                .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(Color.weaveOnPrimary)
                .frame(width: 50, height: 50)
                .background(Color.weavePrimary, in: Circle())
                .frame(width: 64, height: 64)
                .background { PowerRing(stage: display.stage, active: active) }
                .contentShape(Circle())
        }
        .buttonStyle(WeaveTapFeedback())
        .disabled(!display.canToggle)
        .keyboardShortcut(.return, modifiers: .command)
        // Felt through the trackpad when the connection really changes, not when the button is pressed.
        .sensoryFeedback(.levelChange, trigger: display.state.isConnected) { _, _ in active }
        .accessibilityLabel(L(display.state == .starting ? "取消连接" : display.canStop ? "断开" : "连接"))
        .accessibilityHint(L(display.disabledReason ?? ""))
        .help(L(display.disabledReason ?? (display.state == .starting ? "取消连接" : display.canStop ? "断开" : "连接")))
    }
}

/// The ring around the button: an arc runs along a faint track while connecting, then closes into one
/// even ring that stays for as long as the connection does.
struct PowerRing: View {
    static let diameter: CGFloat = 60
    static let width: CGFloat = 2
    let stage: WeaveStage
    var active = true
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var spin = Spin()

    /// Turns only while an arc is there to be seen turning, and stops where it is.
    private final class Spin {
        private var last: Date?
        private var degrees = -90.0

        func angle(at date: Date, turning: Bool) -> Angle {
            if turning, let last { degrees += min(0.1, max(0, date.timeIntervalSince(last))) * 240 }
            last = turning ? date : nil
            degrees = degrees.truncatingRemainder(dividingBy: 360)
            return .degrees(degrees)
        }
    }

    private var arc: CGFloat {
        switch stage {
        case .idle, .frayed: 0
        case .weaving: 0.25
        case .woven: 1
        }
    }

    var body: some View {
        let turning = stage == .weaving && active && !reduceMotion
        ZStack {
            Circle()
                .stroke(Color.weavePrimary.opacity(0.16), lineWidth: Self.width)
                .opacity(stage == .weaving ? 1 : 0)
            TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !turning)) { timeline in
                Circle()
                    .trim(from: 0, to: arc)
                    .stroke(Color.weavePrimary, style: StrokeStyle(lineWidth: Self.width, lineCap: .round))
                    // Quieter than the button once there is nothing left to wait for.
                    .opacity(stage == .weaving ? 0.9 : stage == .woven ? 0.3 : 0)
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.45), value: stage)
                    .rotationEffect(spin.angle(at: timeline.date, turning: turning))
            }
        }
        .frame(width: Self.diameter, height: Self.diameter)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.45), value: stage)
        .accessibilityHidden(true)
    }
}

private struct LiveHomeMetrics: View {
    @ObservedObject var live: LiveMeter
    let measure: @MainActor () -> Void

    var body: some View { HomeMetrics(reading: live.reading, measure: measure) }
}

private struct HomeMetrics: View {
    let reading: LiveReading
    let measure: @MainActor () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var painted: Bool { WeavePalette.current.art != nil }

    var body: some View {
        VStack(spacing: 14) {
            HStack(alignment: .top, spacing: 0) {
                metric("下载", HomeDisplay.rate(reading.download), .leading)
                Button(action: measure) {
                    metric("延迟", latency, .center)
                        .contentTransition(.opacity)
                        .animation(reduceMotion ? nil : .easeOut(duration: 0.2), value: reading.latency)
                }
                .buttonStyle(WeaveTapFeedback())
                .help(L("重新检测延迟"))
                metric("上传", HomeDisplay.rate(reading.upload), .trailing)
            }
            Sparkline(values: reading.history)
                .stroke(painted ? Color.weaveCanvasInk : .weaveGood, style: StrokeStyle(lineWidth: 1.2, lineCap: .round, lineJoin: .round))
                .frame(height: 22)
                .opacity(0.8)
                .accessibilityHidden(true)
        }
    }

    private var latency: String {
        switch reading.latency {
        case .unknown: "—"
        case .measuring: L("检测中")
        case .failed: L("超时")
        case let .milliseconds(value): "\(value) ms"
        }
    }

    private func metric(_ title: String, _ value: String, _ alignment: HorizontalAlignment) -> some View {
        VStack(alignment: alignment, spacing: 3) {
            Text(value).font(.system(size: 23, weight: .medium)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.78)
            Text(L(title)).font(.system(size: 13)).foregroundStyle(painted ? Color.weaveCanvasInk : .weaveMuted)
        }
        .foregroundStyle(Color.weaveCanvasInk)
        .frame(maxWidth: .infinity, alignment: Alignment(horizontal: alignment, vertical: .center))
        .contentShape(Rectangle())
    }
}

private struct Sparkline: Shape {
    let values: [Int]

    func path(in rect: CGRect) -> Path {
        var path = Path()
        guard values.count > 1, let peak = values.max() else { return path }
        for (index, value) in values.enumerated() {
            let point = CGPoint(x: rect.minX + rect.width * CGFloat(index) / CGFloat(values.count - 1),
                                y: rect.maxY - 1 - (rect.height - 2) * CGFloat(value) / CGFloat(max(1, peak)))
            if index == 0 { path.move(to: point) } else { path.addLine(to: point) }
        }
        return path
    }
}

/// View-only search. The alias and the normalized original name are both
/// searchable, but an alias-less miss never normalizes the same name twice.
/// The selected aliases are captured once per real chooser body, not cached.
enum HomeNodeSearch {
    static func matching(_ nodes: [String], aliases: [String: String], query: String,
                         displayLabel: (String) -> String = ClashNodeNames.display) -> [String] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nodes }
        return nodes.filter { node in
            if let alias = aliases[node], alias.localizedCaseInsensitiveContains(trimmed) { return true }
            return displayLabel(node).localizedCaseInsensitiveContains(trimmed)
        }
    }

    static func label(_ node: String, aliases: [String: String]) -> String {
        aliases[node] ?? ClashNodeNames.display(node)
    }
}

/// Where Android opens its exit chooser: the subscription, then its nodes.
private struct ExitPopover: View {
    @Environment(\.dismiss) private var dismiss
    let display: HomeDisplay
    let actions: HomeActions
    @State private var query = ""
    @FocusState private var searching: Bool

    var body: some View {
        let subscription = display.subscription
        let aliases = display.library.selectedAliases
        let matches = HomeNodeSearch.matching(display.nodes, aliases: aliases, query: query)
        let all = query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        VStack(alignment: .leading, spacing: 10) {
            Picker(L("订阅"), selection: Binding(get: { display.selectedSubscriptionID }, set: { actions.selectSubscription($0) })) {
                if subscription == nil { Text(L("请选择")).tag(display.selectedSubscriptionID) }
                ForEach(display.subscriptions) { Text($0.name).tag(Optional($0.id)) }
            }
            TextField(L("搜索节点"), text: $query)
                .textFieldStyle(.plain)
                .focused($searching)
                // Return takes the first match, so a node is a few letters away.
                .onSubmit {
                    guard !all, let first = matches.first else { return }
                    actions.selectNode(first)
                    dismiss()
                }
                .padding(.horizontal, 11)
                .frame(height: 34)
                .background(Color.weaveHover, in: RoundedRectangle(cornerRadius: 10))
            ScrollViewReader { scroll in
                ScrollView {
                    LazyVStack(spacing: 5) {
                        if all {
                            if !display.groups.isEmpty {
                                ForEach(display.groups) { group($0) }
                                Divider().padding(.vertical, 3)
                            }
                            option(L("自动选择"), L("按延迟自动测试"), node: nil)
                        } else if matches.isEmpty {
                            Text(L("没有匹配的节点")).font(.system(size: 13)).foregroundStyle(Color.weaveMuted)
                                .frame(maxWidth: .infinity, minHeight: 60)
                        }
                        ForEach(matches, id: \.self) { option(HomeNodeSearch.label($0, aliases: aliases), nil, node: $0) }
                    }
                }
                .onAppear {
                    searching = true
                    if display.mainGroup == nil, let node = display.selectedNode { scroll.scrollTo(node, anchor: .center) }
                }
            }
            .frame(height: 300)
        }
        .padding(12)
        .frame(width: 340)
    }

    private func group(_ value: CustomGroup) -> some View {
        row(value.name, L(value.strategy.title), selected: display.mainGroup == value.id) { actions.selectGroup(value.id) }
    }

    private func option(_ title: String, _ subtitle: String?, node: String?) -> some View {
        row(title, subtitle, selected: display.mainGroup == nil && display.selectedNode == node) { actions.selectNode(node) }
    }

    private func row(_ title: String, _ subtitle: String?, selected: Bool, choose: @escaping () -> Void) -> some View {
        Button {
            choose()
            dismiss()
        } label: {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.system(size: 13, weight: .semibold)).lineLimit(1)
                    if let subtitle { Text(subtitle).font(.caption2).foregroundStyle(Color.weaveMuted) }
                }
                Spacer()
                if selected { Image(systemName: "checkmark").font(.system(size: 11, weight: .black)) }
            }
            .foregroundStyle(Color.weaveInk)
            .padding(.horizontal, 11)
            .frame(minHeight: 38)
            .weaveHover(radius: 10, resting: selected ? .weaveSelection : .clear)
            .contentShape(Rectangle())
        }
        .buttonStyle(WeaveTapFeedback())
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
