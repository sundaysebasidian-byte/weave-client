import AppKit
import SwiftUI
import WeaveCoreBroker

struct DiagnosticsView: View {
    @EnvironmentObject private var model: AppModel
    let active: Bool
    @State private var tab = Tab.check

    enum Tab: CaseIterable {
        case check, connections
        var title: String { self == .check ? "网络与隐私" : "实时连接" }
    }

    var body: some View {
        WeavePage {
            PageHeader(title: "检测") {
                WeaveSegments(values: Tab.allCases, title: \.title, selected: tab) { tab = $0 }
            }
            switch tab {
            case .check: NetworkCheckView()
            case .connections: ConnectionsView()
            }
        }
        .onChange(of: active && tab == .connections, initial: true) { _, watching in
            model.core.watchingConnections = watching
        }
        .onDisappear { model.core.watchingConnections = false }
    }
}

private struct NetworkCheckView: View {
    @EnvironmentObject private var model: AppModel
    @State private var running = false
    @State private var exit: NetworkCheck.Exit?
    @State private var names: Bool?
    @State private var sites: [String: NetworkCheck.SiteResult] = [:]
    @State private var task: Task<Void, Never>?
    /// The route the shown results were measured on.
    @State private var measured = MacConnectionState.stopped

    var body: some View {
        HStack {
            Text(L(model.core.state.isConnected ? "检测经过当前连接" : "未连接，检测的是本机直接出网"))
                .font(.system(size: 13))
                .foregroundStyle(Color.weaveMuted)
            Spacer()
            if running {
                ProgressView().controlSize(.small)
                Button(L("停止")) { cancel() }
            } else {
                Button(L("运行检测"), action: run).buttonStyle(.weavePrimary)
            }
        }
        .onChange(of: model.core.state) { _, state in
            guard state != measured else { return }
            cancel()
            exit = nil
            names = nil
            sites = [:]
        }
        if let exit {
            WeaveGroup(title: "出口") {
                value("globe", "IPv4", exit.ipv4)
                value("globe.badge.chevron.backward", "IPv6", exit.ipv6, missing: "未取得")
                value("mappin.and.ellipse", "位置", [exit.country, exit.city].compactMap { $0 }.joined(separator: " · "))
                value("building.2", "网络运营方", exit.network)
                WeaveRow("lock.shield", "DNS", subtitle: dnsDetail) {
                    Image(systemName: names == true ? "checkmark.circle.fill" : "exclamationmark.circle")
                        .foregroundStyle(names == true ? Color.weaveGood : Color.weaveMuted)
                }
            }
        }
        if !sites.isEmpty || running {
            WeaveGroup(title: "常用服务") {
                ForEach(NetworkCheck.sites) { site in
                    WeaveRow(title: site.name, verbatim: true) {
                        Image(systemName: "link")
                    } trailing: {
                        result(sites[site.id])
                    }
                }
            }
            Text(L("只代表入口有响应，不代表账号或内容可用。"))
                .font(.system(size: 12))
                .foregroundStyle(Color.weaveMuted)
        }
    }

    private var dnsDetail: String {
        switch names {
        case true?: "域名由 Weave 解析"
        case false?: measured == .localProxy ? "系统代理模式不接管 DNS" : "域名由系统解析"
        case nil: "无法解析测试域名"
        }
    }

    private func value(_ symbol: String, _ title: String, _ text: String?, missing: String = "未知") -> some View {
        WeaveRow(symbol, title) {
            Text(text.flatMap { $0.isEmpty ? nil : $0 } ?? L(missing))
                .font(.system(size: 13))
                .monospacedDigit()
                .foregroundStyle(Color.weaveMuted)
                .textSelection(.enabled)
        }
    }

    @ViewBuilder private func result(_ result: NetworkCheck.SiteResult?) -> some View {
        switch result {
        case let .reachable(milliseconds, country)?:
            Text([country, "\(milliseconds) ms"].compactMap { $0 }.joined(separator: " · "))
                .font(.system(size: 13)).monospacedDigit().foregroundStyle(Color.weaveGood)
        case let .limited(status)?:
            Text("\(L("受限")) · \(status)").font(.system(size: 13)).foregroundStyle(Color.weaveMuted)
        case .unreachable?:
            Text(L("无响应")).font(.system(size: 13)).foregroundStyle(Color.weaveError)
        case nil:
            Text("…").foregroundStyle(Color.weaveMuted)
        }
    }

    private func cancel() {
        task?.cancel()
        task = nil
        running = false
    }

    private func run() {
        cancel()
        running = true
        exit = nil
        sites = [:]
        measured = model.core.state
        task = Task {
            let check = NetworkCheck()
            async let found = check.exit()
            async let resolved = NetworkCheck.resolvesThroughWeave()
            let (address, names) = await (found, resolved)
            guard !Task.isCancelled else { return }
            self.names = names
            exit = address
            await withTaskGroup(of: (String, NetworkCheck.SiteResult).self) { group in
                for site in NetworkCheck.sites { group.addTask { (site.id, await check.probe(site)) } }
                for await (id, value) in group where !Task.isCancelled { sites[id] = value }
            }
            guard !Task.isCancelled else { return }
            running = false
        }
    }
}

private struct ConnectionsView: View {
    @EnvironmentObject private var model: AppModel
    @State private var query = ""

    private var shown: [CoreConnection] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return model.core.connections }
        return model.core.connections.filter {
            $0.host.localizedCaseInsensitiveContains(trimmed) || $0.process.localizedCaseInsensitiveContains(trimmed)
                || $0.exit.localizedCaseInsensitiveContains(trimmed)
        }
    }

    var body: some View {
        if !model.core.state.isConnected {
            WeaveGroup { WeaveEmpty(text: "连接后在这里查看正在进行的连接") }
        } else {
            HStack(spacing: 12) {
                TextField(L("搜索域名、应用或节点"), text: $query)
                    .textFieldStyle(.plain)
                    .padding(.horizontal, 12)
                    .frame(height: 34)
                    .weaveRaised(radius: 17)
                Button(L("全部关闭")) { Task { await model.core.closeConnection(nil) } }
                    .disabled(model.core.connections.isEmpty)
            }
            WeaveGroup {
                if shown.isEmpty { WeaveEmpty(text: "没有匹配的连接") }
                LazyVStack(spacing: 0) {
                    ForEach(shown) { row($0) }
                }
            }
        }
    }

    private func row(_ connection: CoreConnection) -> some View {
        let app = Self.application(connection.process)
        let subtitle = [app.name, displayNodeName(connection.exit), connection.rule, connection.network.uppercased()]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        return WeaveRow(title: "\(connection.host):\(connection.port)", subtitle: subtitle, verbatim: true) {
            if let path = app.path {
                Image(nsImage: NSWorkspace.shared.icon(forFile: path)).resizable()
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
                Task { await model.core.closeConnection(connection.id) }
            }
        }
    }

    /// The application bundle a program belongs to, or the program's own name.
    static func application(_ path: String) -> (name: String, path: String?) {
        guard !path.isEmpty else { return ("", nil) }
        if let range = path.range(of: ".app/") {
            let bundle = String(path[..<range.upperBound].dropLast())
            return (((bundle as NSString).lastPathComponent as NSString).deletingPathExtension, bundle)
        }
        return ((path as NSString).lastPathComponent, nil)
    }
}
