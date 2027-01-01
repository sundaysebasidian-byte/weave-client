import AppKit
import SwiftUI
import UniformTypeIdentifiers
import WeaveCoreRuntime
import WeaveImport

/// Android's routing page: mode, per-app exits, overseas services, local rules, mainland direct.
struct RoutesView: View {
    @EnvironmentObject private var model: AppModel
    @State private var addingRule = false
    @StateObject private var appIcons = ApplicationRuleIconCache()
    var active = true

    var body: some View {
        WeavePage {
            PageHeader(title: "分流") {
                WeaveSegments(values: RoutingSettings.Mode.allCases, title: \.title, selected: model.routing.mode) { mode in
                    model.updateRouting { $0.mode = mode }
                }
            }
            if model.routing.mode != .rule {
                Text(L(model.routing.mode == .global ? "全局模式下所有流量走默认出口，分流规则暂不生效；策略包仍然生效"
                       : "直连模式下所有流量不经过代理，分流规则暂不生效；策略包仍然生效"))
                    .font(.system(size: 13))
                    .foregroundStyle(Color.weaveMuted)
            }
            Group {
                RouteTestSection()
                GroupsSection()
                apps
                services
                rules
                RuleSetsSection()
                HostsSection()
            }
            .opacity(model.routing.mode == .rule ? 1 : 0.5)
            // The rest applies in every mode, apart from the first row.
            builtIn
            PolicyPackSection()
            ConfigOverrideSection()
        }
        .sheet(isPresented: $addingRule) { LocalRuleSheet().environmentObject(model) }
        .onChange(of: active) { _, visible in if !visible { appIcons.clear() } }
        .onDisappear { appIcons.clear() }
    }

    private var builtIn: some View {
        WeaveGroup(title: "内置策略") {
            policy("globe.asia.australia", "国内智能直连", "国内域名和 IP 不经过代理", \.cnDirect)
                .opacity(model.routing.mode == .rule ? 1 : 0.5)
            policy("eye.slash", "屏蔽成人网站", nil, \.blockAdult)
            policy("hand.raised", "屏蔽广告和跟踪", nil, \.blockAds)
        }
    }

    private func policy(_ symbol: String, _ title: String, _ subtitle: String?,
                        _ key: WritableKeyPath<RoutingSettings, Bool> & Sendable) -> some View {
        WeaveRow(symbol, title, subtitle: subtitle) {
            Toggle(L(title), isOn: Binding(get: { model.routing[keyPath: key] },
                                           set: { value in model.updateRouting { $0[keyPath: key] = value } }))
                .toggleStyle(.switch)
                .labelsHidden()
        }
    }

    private var apps: some View {
        WeaveGroup(title: "应用", action: ("添加应用", addApps), growing: true) {
            if model.routing.apps.isEmpty { WeaveEmpty(text: "给某个应用单独指定出口，例如让浏览器走指定节点") }
            ForEach(model.routing.apps) { rule in
                WeaveRow(title: rule.name, verbatim: true) {
                    // A hidden retained page must neither resolve icons again nor
                    // retain the cached images when somebody is viewing another page.
                    if active { Image(nsImage: appIcons.image(for: rule.path)).resizable() }
                    else { Color.clear }
                } trailing: {
                    ExitPicker(choice: rule.exit) { exit in
                        model.updateRouting { settings in
                            guard let index = settings.apps.firstIndex(where: { $0.path == rule.path }) else { return }
                            settings.apps[index].exit = exit
                        }
                    }
                    WeaveIconButton(symbol: "trash", label: "删除", destructive: true) {
                        model.updateRouting { $0.apps.removeAll { $0.path == rule.path } }
                    }
                }
            }
        }
    }

    private var services: some View {
        WeaveGroup(title: "海外服务") {
            ForEach(ServiceKind.allCases) { kind in
                WeaveRow(kind.symbol, kind.title) {
                    ExitPicker(choice: model.routing.services[kind.rawValue] ?? .main) { exit in
                        model.updateRouting { $0.services[kind.rawValue] = exit == .main ? nil : exit }
                    }
                }
            }
        }
    }

    private var rules: some View {
        WeaveGroup(title: "本地域名 / IP", action: ("添加规则", { addingRule = true }), growing: true) {
            if model.routing.rules.isEmpty { WeaveEmpty(text: "按域名或 IP 网段指定出口，优先于服务分类和国内直连") }
            ForEach(model.routing.rules) { rule in
                WeaveRow(title: rule.value, subtitle: summary(rule), verbatim: true) {
                    Image(systemName: rule.expires != nil ? "clock" : rule.kind == .cidr ? "number" : "link")
                } trailing: {
                    ExitPicker(choice: rule.exit) { exit in update(rule) { $0.exit = exit } }
                    Toggle("", isOn: Binding(get: { rule.enabled }, set: { value in update(rule) { $0.enabled = value } }))
                        .toggleStyle(.switch)
                        .controlSize(.mini)
                        .labelsHidden()
                    WeaveIconButton(symbol: "trash", label: "删除", destructive: true) {
                        model.updateRouting { $0.rules.removeAll { $0.id == rule.id } }
                    }
                }
            }
        }
    }

    private func summary(_ rule: LocalRule) -> String {
        var parts = [L(rule.kind.title)]
        if let port = rule.port { parts.append(L("端口") + " " + port) }
        if let transport = rule.transport { parts.append(transport.uppercased()) }
        if let expires = rule.expires {
            parts.append(rule.isExpired ? L("已过期") : L("到 %@ 为止", expires.formatted(date: .omitted, time: .shortened)))
        }
        return parts.joined(separator: " · ")
    }

    private func update(_ rule: LocalRule, _ change: @escaping (inout LocalRule) -> Void) {
        model.updateRouting { settings in
            guard let index = settings.rules.firstIndex(where: { $0.id == rule.id }) else { return }
            change(&settings.rules[index])
        }
    }

    private func addApps() {
        let panel = NSOpenPanel()
        panel.directoryURL = URL(fileURLWithPath: "/Applications", isDirectory: true)
        panel.allowedContentTypes = [.application]
        panel.allowsMultipleSelection = true
        panel.canChooseDirectories = false
        panel.message = L("选择要单独分流的应用")
        guard panel.runModal() == .OK else { return }
        model.updateRouting { settings in
            for url in panel.urls {
                let path = url.resolvingSymlinksInPath().path
                guard !settings.apps.contains(where: { $0.path == path }) else { continue }
                var name = FileManager.default.displayName(atPath: path)
                if name.hasSuffix(".app") { name.removeLast(4) }
                settings.apps.append(AppRule(path: path, name: name, exit: .main))
            }
        }
    }
}

/// A small page-owned cache. Never persist filesystem paths/images; discard
/// all entries when the route page is hidden or the main window is retired.
@MainActor
final class ApplicationRuleIconCache: ObservableObject {
    private static let capacity = 32
    private let load: @MainActor (String) -> NSImage
    private var images: [String: NSImage] = [:]
    private var recency: [String] = []

    init(load: @escaping @MainActor (String) -> NSImage = { NSWorkspace.shared.icon(forFile: $0) }) {
        self.load = load
    }

    var count: Int { images.count }

    func image(for path: String) -> NSImage {
        if let image = images[path] {
            recency.removeAll { $0 == path }
            recency.append(path)
            return image
        }
        if recency.count == Self.capacity {
            images.removeValue(forKey: recency.removeFirst())
        }
        let image = load(path)
        images[path] = image
        recency.append(path)
        return image
    }

    func clear() {
        images.removeAll(keepingCapacity: false)
        recency.removeAll(keepingCapacity: false)
    }
}

private struct LocalRuleSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var kind = LocalRule.Kind.suffix
    @State private var value = ""
    @State private var port = ""
    @State private var transport = ""
    /// Minutes the rule stays active; zero keeps it.
    @State private var lifetime = 0
    @State private var exit = ExitChoice.main
    @State private var problem: String?

    private var example: String {
        switch kind {
        case .suffix, .domain: "example.com"
        case .keyword: "google"
        case .cidr: "203.0.113.0/24"
        case .port: "8000-9000"
        case .network: "udp"
        case .process: "ssh"
        case .geosite: "netflix"
        case .geoip: "JP"
        case .expression: "(*.example.test | api.test) & tcp & port:443"
        }
    }

    var body: some View {
        SheetFrame(title: "添加规则", width: 460) {
            Picker(L("类型"), selection: Binding(get: { kind }, set: { kind = $0; problem = nil })) {
                ForEach(LocalRule.Kind.allCases, id: \.self) { Text(L($0.title)).tag($0) }
            }
            SheetField(prompt: example, text: $value, monospaced: true)
                .onSubmit(save)
            if kind == .expression {
                Text(L("用 | 表示“或”、& 表示“且”、! 表示“非”，可加括号；支持域名、*.域名、tcp、udp、port:443"))
                    .font(.system(size: 12))
                    .foregroundStyle(Color.weaveMuted)
            }
            if takesQualifiers {
                HStack(spacing: 10) {
                    SheetField(prompt: L("仅限端口（可选）"), text: $port, monospaced: true)
                    Picker("", selection: $transport) {
                        Text("TCP + UDP").tag("")
                        Text("TCP").tag("tcp")
                        Text("UDP").tag("udp")
                    }
                    .labelsHidden()
                    .frame(width: 130)
                }
            }
            Picker(L("有效期"), selection: $lifetime) {
                Text(L("一直")).tag(0)
                Text(L("1 小时")).tag(60)
                Text(L("1 天")).tag(1440)
            }
            HStack {
                Text(L("出口")).font(.system(size: 14)).foregroundStyle(Color.weaveInk)
                Spacer()
                ExitPicker(choice: exit) { exit = $0 }
            }
            if let problem {
                Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError)
            }
            HStack {
                Spacer()
                Button(L("取消")) { dismiss() }.keyboardShortcut(.cancelAction)
                Button(L("添加"), action: save)
                    .buttonStyle(.weavePrimary)
                    .disabled(value.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
    }

    /// A combined rule names its own ports and protocol.
    private var takesQualifiers: Bool { kind != .port && kind != .network && kind != .expression }

    private func save() {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let qualified = takesQualifiers
        let ports = qualified ? port.trimmingCharacters(in: .whitespaces) : ""
        if let issue = LocalRule.problem(kind, trimmed) ?? (ports.isEmpty ? nil : LocalRule.portProblem(ports)) {
            problem = issue
            return
        }
        // Process and category names are matched as written; domains are not case sensitive.
        let keepsCase = kind == .cidr || kind == .process || kind == .geoip
        var rule = LocalRule(kind: kind, value: keepsCase ? trimmed : trimmed.lowercased(), exit: exit)
        if !ports.isEmpty { rule.port = ports }
        if qualified && !transport.isEmpty { rule.transport = transport }
        if lifetime > 0 { rule.expires = Date().addingTimeInterval(Double(lifetime) * 60) }
        model.updateRouting { $0.rules.append(rule) }
        dismiss()
    }
}

/// Fixed addresses and per-domain DNS servers.
struct HostsSection: View {
    @EnvironmentObject private var model: AppModel
    @State private var adding = false

    var body: some View {
        WeaveGroup(title: "Hosts 与域名 DNS", action: ("添加", { adding = true }), growing: true) {
            if model.routing.hosts.isEmpty && model.routing.dnsRules.isEmpty {
                WeaveEmpty(text: "给域名固定地址，或指定解析它的 DNS 服务器")
            }
            ForEach(model.routing.hosts) { item in
                WeaveRow(title: item.domain, subtitle: item.value, verbatim: true) {
                    Image(systemName: "pin")
                } trailing: {
                    WeaveIconButton(symbol: "trash", label: "删除", destructive: true) {
                        model.updateRouting { $0.hosts.removeAll { $0.id == item.id } }
                    }
                }
            }
            ForEach(model.routing.dnsRules) { item in
                WeaveRow(title: item.domain, subtitle: "DNS · " + item.value, verbatim: true) {
                    Image(systemName: "magnifyingglass")
                } trailing: {
                    WeaveIconButton(symbol: "trash", label: "删除", destructive: true) {
                        model.updateRouting { $0.dnsRules.removeAll { $0.id == item.id } }
                    }
                }
            }
        }
        .sheet(isPresented: $adding) { OverrideSheet().environmentObject(model) }
    }
}

private struct OverrideSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var server = false
    @State private var domain = ""
    @State private var value = ""
    @State private var problem: String?

    var body: some View {
        SheetFrame(title: "Hosts 与域名 DNS", width: 460) {
            WeaveSegments(values: [false, true], title: { $0 ? "指定 DNS" : "固定地址" }, selected: server) {
                server = $0
                problem = nil
            }
            SheetField(prompt: "example.com / +.example.com", text: $domain, monospaced: true)
            SheetField(prompt: server ? "https://dns.example/dns-query / 192.0.2.53" : "192.0.2.1", text: $value, monospaced: true)
                .onSubmit(save)
            if let problem { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            HStack {
                Spacer()
                Button(L("取消")) { dismiss() }.keyboardShortcut(.cancelAction)
                Button(L("添加"), action: save)
                    .buttonStyle(.weavePrimary)
                    .disabled(domain.isEmpty || value.isEmpty)
            }
        }
    }

    private func save() {
        do {
            let name = try CoreConfiguration.overrideDomain(domain.trimmingCharacters(in: .whitespacesAndNewlines))
            let target = value.trimmingCharacters(in: .whitespacesAndNewlines)
            let item = DomainOverride(domain: name, value: server ? try CoreConfiguration.domainResolver(target)
                                      : try CoreConfiguration.address(target))
            let count = server ? model.routing.dnsRules.count : model.routing.hosts.count
            guard count < 64 else {
                problem = L("数量超过上限")
                return
            }
            model.updateRouting { settings in
                if server { settings.dnsRules.append(item) } else { settings.hosts.append(item) }
            }
            dismiss()
        } catch {
            problem = describe(error)
        }
    }
}

/// Android's route check: what a name or address would match, read from the current settings.
struct RouteTestSection: View {
    @EnvironmentObject private var model: AppModel
    @State private var query = ""
    @State private var result: RouteExplanation?

    var body: some View {
        WeaveGroup(title: "分流测试") {
            HStack(spacing: 10) {
                SheetField(prompt: L("输入域名或 IP，看它走哪个出口"), text: $query, monospaced: true)
                    .onSubmit(run)
                Button(L("测试"), action: run).disabled(query.trimmingCharacters(in: .whitespaces).isEmpty)
            }
            if let result {
                HStack(spacing: 8) {
                    Image(systemName: "arrow.turn.down.right").foregroundStyle(Color.weaveMuted)
                    Text(result.reason).foregroundStyle(Color.weaveMuted)
                    Spacer(minLength: 8)
                    Text(result.exitName ?? result.exit.map(model.exitTitle) ?? L("按地理库判断")).fontWeight(.medium)
                }
                .font(.system(size: 13))
                .foregroundStyle(Color.weaveInk)
            }
        }
        .onChange(of: model.routing) { result = nil }
    }

    private func run() {
        let host = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !host.isEmpty else { return }
        let settings = model.routing
        var entries: [UUID: [String]] = [:]
        for set in settings.ruleSets where set.enabled { entries[set.id] = model.ruleEntries(set.id) }
        result = RouteExplanation.explain(host, settings: settings, ruleEntries: entries, catalog: ServiceCatalog.bundled,
                                          lists: .bundled,
                                          policy: PolicyPack.activeRules(model.policyPacks),
                                          configOverride: model.configOverride.active.flatMap { try? OverrideDocument.read($0) })
    }
}
