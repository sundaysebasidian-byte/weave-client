import AppKit
import SwiftUI
import WeaveCoreBroker

struct DiagnosticsView: View {
    @EnvironmentObject private var model: AppModel
    let active: Bool
    @ObservedObject var session: DiagnosticsSession
    @ObservedObject private var presence = WindowPresence.shared

    enum Tab: CaseIterable {
        case check, tools, connections, traffic
        var title: String {
            switch self {
            case .check: "网络"
            case .tools: "线路"
            case .connections: "连接"
            case .traffic: "流量"
            }
        }
    }

    var body: some View {
        WeavePage {
            PageHeader(title: "检测") {
                WeaveSegments(values: Tab.allCases, title: \.title, selected: session.tab) { session.tab = $0 }
            }
            switch session.tab {
            case .check: NetworkCheckView(run: session.network)
            case .tools: LineToolsView(run: session.tools)
            case .connections: ConnectionsView(feed: model.core.feed)
            case .traffic:
                if active && presence.visible { TrafficView(store: model.traffic) }
            }
        }
        .onChange(of: active && presence.visible && session.tab == .connections, initial: true) { _, watching in
            model.core.watchingConnections = watching
        }
        .onDisappear { model.core.watchingConnections = false }
    }
}

struct NetworkCheckView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ObservedObject var run: NetworkCheckRun

    private var running: Bool { run.running }
    private var names: Bool? { run.names }

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            if let exit = run.exit {
                verdict(exit)
                HStack(alignment: .top, spacing: 16) {
                    addresses(exit)
                    services
                }
                // The earlier answers step back while they are checked again.
                .opacity(run.waiting ? 0.55 : 1)
                HStack(spacing: 12) {
                    Button(L(running ? "停止" : "重新检测")) { if running { run.stop() } else { start() } }
                        .environment(\.onPainting, true)
                    Text(L("只代表入口有响应，不代表账号或内容可用。"))
                        .font(.system(size: 12))
                        .foregroundStyle(Color.weaveMuted)
                }
            } else {
                WeaveMoment(stage: running ? .weaving : .idle, title: L(running ? "正在检测" : "看看你从哪里出网"),
                            detail: L(model.core.state.isConnected ? "检测经过当前连接" : "未连接，检测的是本机直接出网")) {
                    if running { Button(L("停止")) { run.stop() } }
                    else { Button(L("开始检测"), action: start).buttonStyle(.weaveLarge) }
                }
                .modifier(OnPaper())
                .padding(.top, 24)
            }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.25), value: [run.exit != nil, run.waiting])
        // The route may have changed while another page was open.
        .onChange(of: model.core.state, initial: true) { _, state in run.routeChanged(to: state) }
    }

    private func start() { run.start(on: model.core.state) }

    private func verdict(_ exit: NetworkCheck.Exit) -> some View {
        let place = exit.country ?? exit.ipv4 ?? exit.ipv6
        return HStack(spacing: 24) {
            VStack(alignment: .leading, spacing: 6) {
                Text(place.map { L("出口在 %@", $0) } ?? L("没有取得出口地址"))
                    .font(.custom("Songti SC", size: 28).weight(.bold))
                    .foregroundStyle(Color.weaveInk)
                    .lineLimit(2)
                    .minimumScaleFactor(0.7)
                Text(L(dnsDetail)).font(.system(size: 13)).foregroundStyle(Color.weaveMuted)
            }
            Spacer(minLength: 0)
            WeaveStrands(stage: running ? .weaving : place == nil ? .frayed : .woven, home: false)
                .frame(maxWidth: 260)
                .frame(height: 92)
        }
        .padding(.horizontal, 4)
        .modifier(OnPaper())
    }

    private func addresses(_ exit: NetworkCheck.Exit) -> some View {
        WeaveGroup(title: "出口") {
            value("globe", "IPv4", exit.ipv4, missing: "未取得")
            value("globe.badge.chevron.backward", "IPv6", exit.ipv6, missing: "未取得")
            value("mappin.and.ellipse", "位置", [exit.country, exit.city].compactMap { $0 }.joined(separator: " · "))
            value("building.2", "网络运营方", exit.network)
            WeaveRow("lock.shield", "DNS") {
                Image(systemName: names == true ? "checkmark" : "exclamationmark.circle")
                    .foregroundStyle(names == true ? Color.weaveGood : Color.weaveMuted)
                    .help(L(dnsDetail))
                    .accessibilityLabel(L(dnsDetail))
            }
        }
    }

    private var services: some View {
        WeaveGroup(title: "常用服务") {
            ForEach(NetworkCheck.sites) { site in
                HStack(spacing: 12) {
                    Text(site.name).font(.system(size: 14, weight: .medium)).foregroundStyle(Color.weaveInk)
                        .lineLimit(1)
                        .frame(width: 84, alignment: .leading)
                    result(run.sites[site.id])
                }
                .frame(minHeight: 46)
                .padding(.vertical, 3)
            }
        }
    }

    private var dnsDetail: String {
        switch names {
        case true?: "域名由 Weave 解析"
        case false?: run.measured == .localProxy ? "系统代理模式不接管 DNS" : "域名由系统解析"
        case nil: "无法解析测试域名"
        }
    }

    private func value(_ symbol: String, _ title: String, _ text: String?, missing: String = "未知") -> some View {
        let shown = text.flatMap { $0.isEmpty ? nil : $0 } ?? L(missing)
        return WeaveRow(symbol, title) {
            Text(shown)
                .font(.system(size: 13))
                .monospacedDigit()
                .foregroundStyle(Color.weaveMuted)
                .lineLimit(1)
                .truncationMode(.middle)
                .help(shown)
                .textSelection(.enabled)
        }
    }

    @ViewBuilder private func result(_ result: NetworkCheck.SiteResult?) -> some View {
        switch result {
        case let .reachable(milliseconds, country)?:
            // A second is the far end of the line: slower than that is simply full.
            WeaveBar(fraction: Double(milliseconds) / 1000, color: .weaveGood)
            Text([country, "\(milliseconds) ms"].compactMap { $0 }.joined(separator: " · "))
                .font(.system(size: 12)).monospacedDigit().foregroundStyle(Color.weaveMuted).fixedSize()
        case let .limited(status)?:
            Spacer(minLength: 0)
            Text("\(L("受限")) · \(status)").font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
        case .unreachable?:
            Spacer(minLength: 0)
            Text(L("无响应")).font(.system(size: 12)).foregroundStyle(Color.weaveError)
        case nil:
            Spacer(minLength: 0)
            Text(running ? "…" : "—").foregroundStyle(Color.weaveMuted)
        }
    }
}

/// Capture the exact set at the click. A disappearing result never means "all".
struct ClosePlan: Identifiable {
    let id = UUID()
    let session: UUID
    let ids: [String]?

    static func matches(_ connections: [CoreConnection], query: String) -> [CoreConnection] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return connections }
        return connections.filter {
            $0.host.localizedCaseInsensitiveContains(trimmed) || $0.process.localizedCaseInsensitiveContains(trimmed)
                || $0.exit.localizedCaseInsensitiveContains(trimmed) || $0.rule.localizedCaseInsensitiveContains(trimmed)
                || $0.network.localizedCaseInsensitiveContains(trimmed) || String($0.port) == trimmed
        }
    }

    func requests(for current: UUID) -> [String?] {
        guard session == current else { return [] }
        guard let ids else { return [nil] }
        return ids.map { Optional($0) }
    }
}

private struct ConnectionsView: View {
    @EnvironmentObject private var model: AppModel
    @ObservedObject var feed: ConnectionFeed
    @State private var query = ""
    @State private var proposed: ClosePlan?
    @State private var executing: ClosePlan?
    @State private var failed = false
    @StateObject private var icons = ApplicationRuleIconCache()

    var body: some View {
        let shown = ClosePlan.matches(feed.connections, query: query)
        let filtered = !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let action = filtered ? L("关闭匹配项") + " (\(shown.count))" : L("全部关闭")
        if !model.core.state.isConnected {
            WeaveMoment(stage: .idle, title: L("还没有连接"), detail: L("连接后在这里查看正在进行的连接")) { EmptyView() }
                .modifier(OnPaper())
                .padding(.top, 24)
        } else {
            HStack(spacing: 12) {
                TextField(L("搜索域名、应用或节点"), text: $query)
                    .textFieldStyle(.plain)
                    .padding(.horizontal, 12)
                    .frame(height: 34)
                    .weaveRaised(radius: 17)
                if executing != nil { ProgressView().controlSize(.small) }
                Button(action) {
                    proposed = ClosePlan(session: model.core.sessionID, ids: filtered ? shown.map(\.id) : nil)
                }
                .disabled(shown.isEmpty || executing != nil)
                .confirmationDialog(L("关闭连接"), isPresented: Binding(
                    get: { proposed != nil }, set: { if !$0 { proposed = nil } }
                ), titleVisibility: .visible, presenting: proposed) { plan in
                    Button(plan.ids.map { L("关闭匹配项") + " (\($0.count))" } ?? L("全部关闭"), role: .destructive) {
                        executing = plan
                    }
                    Button(L("取消"), role: .cancel) {}
                }
            }
            .task(id: executing?.id) {
                guard let plan = executing else { return }
                defer { if executing?.id == plan.id { executing = nil } }
                failed = false
                for id in plan.requests(for: model.core.sessionID) {
                    guard !Task.isCancelled, !model.preferences.locked, model.core.watchingConnections,
                          plan.session == model.core.sessionID else { return }
                    if !(await model.core.closeConnection(id, session: plan.session)) {
                        failed = true
                        break
                    }
                }
                await model.core.refreshConnections(session: plan.session)
            }
            .onChange(of: query) { _, _ in proposed = nil; executing = nil }
            .onChange(of: model.core.sessionID) { _, _ in proposed = nil; executing = nil; failed = false }
            .onDisappear { proposed = nil; executing = nil }
            if failed { Text(L("无法关闭连接")).foregroundStyle(Color.weaveError) }
            WeaveGroup {
                if shown.isEmpty { WeaveEmpty(text: filtered ? "没有匹配的连接" : "现在没有正在进行的连接") }
                LazyVStack(spacing: 0) {
                    ForEach(shown) { row($0) }
                }
                .disabled(executing != nil)
            }
        }
    }

    private func row(_ connection: CoreConnection) -> some View {
        let app = ProgramName.of(connection.process)
        let subtitle = [app.name, displayNodeName(connection.exit), connection.rule, connection.network.uppercased()]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        return WeaveRow(title: "\(connection.host):\(connection.port)", subtitle: subtitle, verbatim: true) {
            if let path = app.bundle {
                Image(nsImage: icons.image(for: path)).resizable()
            } else {
                Image(systemName: "network")
            }
        } trailing: {
            VStack(alignment: .trailing, spacing: 2) {
                Text("↓ \(Bytes.text(connection.download))")
                Text("↑ \(Bytes.text(connection.upload))")
            }
            .font(.system(size: 11))
            .monospacedDigit()
            .foregroundStyle(Color.weaveMuted)
            WeaveIconButton(symbol: "xmark", label: "关闭连接") {
                executing = ClosePlan(session: model.core.sessionID, ids: [connection.id])
            }
        }
    }
}
