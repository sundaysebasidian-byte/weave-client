import AppKit
import Charts
import SwiftUI
import UniformTypeIdentifiers
import WeaveImport

/// Android's bandwidth test and line, NAT, certificate and route tools.
struct LineToolsView: View {
    @EnvironmentObject private var model: AppModel
    @State private var running: Kind?
    @State private var task: Task<Void, Never>?
    @State private var download: Double?
    @State private var upload: Double?
    @State private var line: LatencySummary?
    @State private var nat: LineTools.NATResult?
    @State private var host = ""
    @State private var certificate: LineTools.Certificate?
    @State private var hops: [String] = []
    @State private var problem = ""

    private enum Kind { case speed, line, nat, certificate, trace }

    var body: some View {
        Text(L(model.core.state.isConnected ? "检测经过当前连接" : "未连接，检测的是本机直接出网"))
            .font(.system(size: 13))
            .foregroundStyle(Color.weaveMuted)
        WeaveGroup(title: "带宽测速") {
            WeaveRow("speedometer", "下载与上传", subtitle: "会用掉最多 400 MB 流量") { button(.speed, run: speed) }
            if let download { value("下载", String(format: "%.1f Mbps", download)) }
            if let upload { value("上传", String(format: "%.1f Mbps", upload)) }
        }
        WeaveGroup(title: "线路与网络") {
            WeaveRow("waveform.path.ecg", "线路质量", subtitle: "20 次请求的延迟、抖动和丢失") { button(.line, run: measureLine) }
            if let line {
                value("延迟", "\(line.median) ms（\(line.best)–\(line.worst)）")
                value("抖动", "\(line.jitter) ms")
                value("丢失", "\(line.lost) / \(line.total)")
            }
            WeaveRow("point.3.connected.trianglepath.dotted", "NAT 类型", subtitle: "用 STUN 查看出口的映射方式") {
                button(.nat, run: detectNAT)
            }
            if let nat { Text(describeNAT(nat)).font(.system(size: 13)).foregroundStyle(Color.weaveInk).textSelection(.enabled) }
        }
        WeaveGroup(title: "证书与路由") {
            HStack(spacing: 10) {
                SheetField(prompt: L("输入域名或 IP"), text: $host, monospaced: true)
                button(.certificate, title: "TLS 证书", run: inspect)
                button(.trace, title: "路由追踪", run: trace)
            }
            .padding(.vertical, 6)
            if let certificate {
                value("协议", certificate.protocolName)
                value("证书", certificate.subject)
                value("签发者", certificate.issuer)
                if let expires = certificate.expires { value("到期", expires.formatted(date: .long, time: .omitted)) }
                value("系统信任", L(certificate.trusted ? "是" : "否"))
            }
            if !hops.isEmpty {
                Text(hops.joined(separator: "\n"))
                    .font(.system(size: 12, design: .monospaced))
                    .foregroundStyle(Color.weaveInk)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
                if model.core.state == .tun {
                    Text(L("TUN 模式下只能看到代理链路上的跳点"))
                        .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                }
            }
        }
        if !problem.isEmpty { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
        Color.clear.frame(height: 0).onDisappear { cancel() }
    }

    private func value(_ title: String, _ text: String) -> some View {
        HStack {
            Text(L(title)).font(.system(size: 13)).foregroundStyle(Color.weaveMuted)
            Spacer()
            Text(text).font(.system(size: 13)).monospacedDigit().foregroundStyle(Color.weaveInk).textSelection(.enabled)
        }
        .frame(minHeight: 26)
    }

    @ViewBuilder private func button(_ kind: Kind, title: String = "开始", run: @escaping () -> Void) -> some View {
        if running == kind {
            ProgressView().controlSize(.small)
            Button(L("停止")) { cancel() }
        } else {
            Button(L(title), action: run).disabled(running != nil)
        }
    }

    private func cancel() {
        task?.cancel()
        task = nil
        running = nil
    }

    private func start(_ kind: Kind, _ work: @escaping @MainActor () async throws -> Void) {
        cancel()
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

    private func speed() {
        download = nil
        upload = nil
        start(.speed) {
            download = try await LineTools.speed(upload: false) { download = $0 }
            try Task.checkCancellation()
            upload = try await LineTools.speed(upload: true) { upload = $0 }
        }
    }

    private func measureLine() {
        line = nil
        start(.line) { line = await LineTools.line { line = $0 } }
    }

    private func detectNAT() {
        nat = nil
        start(.nat) { nat = await LineTools.nat() }
    }

    private func describeNAT(_ result: LineTools.NATResult) -> String {
        switch result {
        case let .independent(address): L("端点无关映射（点对点连接通常可用）· %@", address)
        case let .dependent(first, second): L("对称型 NAT（点对点连接通常失败）· %@ / %@", first, second)
        case let .single(address): L("只有一台服务器回应 · %@", address)
        case .blocked: L("没有收到回应：UDP 可能被阻止（分流页的 STUN 拦截会导致这个结果）")
        }
    }

    private func inspect() {
        certificate = nil
        hops = []
        start(.certificate) { certificate = try await LineTools.certificate(host: host) }
    }

    private func trace() {
        certificate = nil
        hops = []
        start(.trace) { try await LineTools.trace(host: host) { hops.append($0) } }
    }
}

/// Daily totals, what used them, and the export Android offers.
struct TrafficView: View {
    @ObservedObject var store: TrafficStore
    @State private var confirming = false
    @State private var exportError: String?
    @State private var pendingRetention: TrafficRetention?
    @State private var confirmRetention = false

    var body: some View {
        let window = TrafficStore.chartWindow(store.ledger)
        let labels = window.days.map { String($0.suffix(5)) }
        let ticks = labels.enumerated().compactMap { index, label in
            (labels.count - 1 - index) % 7 == 0 ? label : nil
        }
        WeaveGroup(title: "记录与隐私") {
            HStack {
                Text(L("流量记录保留期限"))
                Spacer()
                WeaveMenu(label: "流量记录保留期限", values: TrafficRetention.allCases, selected: store.retention, title: { L($0.title) }) { choice in
                    if store.wouldPrune(choice) { pendingRetention = choice; confirmRetention = true }
                    else { store.setRetention(choice) }
                }
            }
            Text(L(store.recording ? "仅保存在本机；应用和出口排行是采样估计。" : "已暂停新记录；原记录保留，不影响连接。"))
                .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.bottom, 6)
        }
        .confirmationDialog(L("缩短保留期限将删除更早记录。"),
                            isPresented: $confirmRetention, presenting: pendingRetention) { choice in
            Button(L("确定"), role: .destructive) {
                store.setRetention(choice)
                pendingRetention = nil
            }
            Button(L("取消"), role: .cancel) { pendingRetention = nil }
        }
        if store.ledger.days.isEmpty {
            WeaveMoment(stage: .idle, title: L(store.recording ? "还没有流量" : "暂停流量记录"),
                        detail: store.recording ? L("连接后在这里统计每天的流量") : nil) { EmptyView() }
                .modifier(OnPaper())
        } else {
            if store.ledger.unusual(today: TrafficStore.day()) {
                WeaveGroup {
                    WeaveRow("exclamationmark.triangle", "今天的流量明显偏高", subtitle: "超过最近一周平均值的三倍") { EmptyView() }
                }
            }
            WeaveGroup(title: "最近 30 天") {
                if window.recorded.isEmpty {
                    WeaveEmpty(text: "最近 30 天没有记录")
                } else {
                    Chart(window.recorded, id: \.day) { item in
                        BarMark(x: .value(L("日期"), String(item.day.suffix(5))), y: .value("MB", Double(item.value.total) / 1_048_576))
                            .foregroundStyle(Color.weaveAccent)
                            .cornerRadius(3)
                    }
                    .chartXScale(domain: labels)
                    .chartXAxis {
                        AxisMarks(values: ticks) { tick in
                            AxisGridLine().foregroundStyle(Color.weaveStroke.opacity(0.6))
                            // A day's own slot is narrower than its date.
                            AxisValueLabel { Text(tick.as(String.self) ?? "").fixedSize() }
                        }
                    }
                    .chartYAxisLabel("MB")
                    .frame(height: 170)
                    .padding(.vertical, 8)
                    Text(L("空白日期没有记录，不代表零流量。"))
                        .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                if let day = window.days.last, let today = store.ledger.days[day] {
                    WeaveRow(title: L("今天 ↓ %@ · ↑ %@", size(today.download), size(today.upload)),
                             subtitle: L("按正在进行的连接估算"), verbatim: true) {
                        Image(systemName: "calendar")
                    } trailing: { EmptyView() }
                }
            }
            ranking("应用排行", \.apps, records: window.recorded)
            ranking("出口排行", \.exits, records: window.recorded)
            HStack {
                Spacer()
                Button(L("导出 CSV"), action: export)
                Button(L("清除记录")) { confirming = true }
            }
            .environment(\.onPainting, true)
            .alert(L("导出失败"), isPresented: Binding(get: { exportError != nil }, set: { if !$0 { exportError = nil } })) {
                Button(L("确定")) { exportError = nil }
            } message: { Text(exportError ?? "") }
            .confirmationDialog(L("清除所有流量记录？"), isPresented: $confirming) {
                Button(L("清除记录"), role: .destructive) { store.clear() }
            }
        }
    }

    private func size(_ bytes: Int64) -> String {
        Bytes.text(UInt64(max(0, bytes)))
    }

    private func top(_ path: KeyPath<TrafficLedger.Day, [String: Int64]>, records: [(day: String, value: TrafficLedger.Day)]) -> [(name: String, bytes: Int64)] {
        var totals: [String: Int64] = [:]
        for item in records { for (name, bytes) in item.value[keyPath: path] { totals[name] = TrafficLedger.saturatingSum(totals[name] ?? 0, bytes) } }
        return totals.sorted { $0.value > $1.value }.prefix(8).map { ($0.key, $0.value) }
    }

    @ViewBuilder private func ranking(_ title: String, _ path: KeyPath<TrafficLedger.Day, [String: Int64]>, records: [(day: String, value: TrafficLedger.Day)]) -> some View {
        let entries = top(path, records: records)
        if !entries.isEmpty {
            WeaveGroup(title: title) {
                ForEach(entries, id: \.name) { entry in
                    VStack(spacing: 6) {
                        HStack {
                            Text(entry.name).font(.system(size: 13)).lineLimit(1)
                            Spacer()
                            Text(size(entry.bytes)).font(.system(size: 13)).monospacedDigit().foregroundStyle(Color.weaveMuted)
                        }
                        WeaveBar(fraction: Double(entry.bytes) / Double(max(1, entries[0].bytes)))
                    }
                    .foregroundStyle(Color.weaveInk)
                    .padding(.vertical, 8)
                }
            }
        }
    }

    private func export() {
        let panel = NSSavePanel()
        panel.allowedContentTypes = [.commaSeparatedText]
        panel.nameFieldStringValue = "weave-traffic-\(TrafficStore.day()).csv"
        guard panel.runModal() == .OK, let url = panel.url else { return }
        do { try Data(store.ledger.csv().utf8).write(to: url, options: .atomic) }
        catch { exportError = error.localizedDescription }
    }
}
