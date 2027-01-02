import AppKit
import SwiftUI
import UniformTypeIdentifiers
import WeaveCoreRuntime
import WeaveImport

/// Android's routing page: mode, per-app exits, overseas services, local rules, mainland direct.
struct RoutesView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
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
                services
                rules
            }
            .opacity(ruled ? 1 : 0.5)
            builtIn
            advanced
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.25), value: entries)
        .overlay(alignment: .bottom) {
            ZStack { if let removal = model.removal { UndoBar(removal: removal).id(removal.id) } }
                .animation(reduceMotion ? nil : .snappy(duration: 0.28), value: model.removal)
        }
        .sheet(isPresented: $addingRule) { LocalRuleSheet().environmentObject(model) }
        .onChange(of: active) { _, visible in if !visible { appIcons.clear() } }
        .onDisappear { appIcons.clear() }
    }

    private var ruled: Bool { model.routing.mode == .rule }

    /// Changes when a row comes or goes, and not when one is edited.
    private var entries: [Int] {
        let routing = model.routing
        return [routing.apps.count, routing.rules.count, routing.groups.count, routing.ruleSets.count,
                routing.hosts.count, routing.dnsRules.count, model.policyPacks.count, routing.mode == .rule ? 1 : 0]
    }

    /// Each part is one row until the user adds something to it.
    private var advanced: some View {
        WeaveGroup(title: "进阶", growing: true) {
            Group {
                GroupsSection()
                RuleSetsSection()
                HostsSection()
            }
            .opacity(ruled ? 1 : 0.5)
            // These apply in every mode.
            PolicyPackSection()
            ConfigOverrideSection()
        }
    }

    private var builtIn: some View {
        WeaveGroup(title: "内置策略") {
            policy("globe.asia.australia", "国内智能直连", "国内域名和 IP 不经过代理", \.cnDirect)
                .opacity(ruled ? 1 : 0.5)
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

    private var services: some View {
        WeaveGroup(title: "服务") {
            ForEach(ServiceKind.allCases) { kind in
                let choice = model.routing.services[kind.rawValue] ?? .main
                WeaveRow(kind.symbol, kind.title, threaded: choice != .main) {
                    ExitPicker(choice: choice) { exit in
                        model.updateRouting { $0.services[kind.rawValue] = exit == .main ? nil : exit }
                    }
                }
            }
        }
    }

    private var rules: some View {
        VStack(alignment: .leading, spacing: 8) {
            WeaveHeading(title: "我的规则") {
                WeaveIconMenu(symbol: "plus", label: "添加规则") {
                    Button(L("应用"), systemImage: "app", action: addApps)
                    Button(L("域名 / IP"), systemImage: "link") { addingRule = true }
                }
            }
            WeaveGroup(growing: true) {
                if model.routing.apps.isEmpty, model.routing.rules.isEmpty {
                    WeaveEmpty(text: "给某个应用、域名或 IP 单独指定出口")
                }
                ForEach(model.routing.apps) { appRow($0) }
                ForEach(model.routing.rules) { ruleRow($0) }
            }
        }
    }

    private func appRow(_ rule: AppRule) -> some View {
        WeaveRow(title: rule.name, verbatim: true, threaded: rule.exit != .main) {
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
                model.removeFromRouting(rule.name) { $0.apps.removeAll { $0.path == rule.path } }
            }
        }
    }

    private func ruleRow(_ rule: LocalRule) -> some View {
        WeaveRow(title: rule.value, subtitle: summary(rule), verbatim: true, threaded: rule.exit != .main && rule.enabled) {
            Image(systemName: rule.expires != nil ? "clock" : rule.kind == .cidr ? "number" : "link")
        } trailing: {
            ExitPicker(choice: rule.exit) { exit in update(rule) { $0.exit = exit } }
            Toggle("", isOn: Binding(get: { rule.enabled }, set: { value in update(rule) { $0.enabled = value } }))
                .toggleStyle(.switch)
                .controlSize(.mini)
                .labelsHidden()
            WeaveIconButton(symbol: "trash", label: "删除", destructive: true) {
                model.removeFromRouting(rule.value) { $0.rules.removeAll { $0.id == rule.id } }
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

/// Something just left the page. It lies over the content, so it is the one dark sheet on it.
struct UndoBar: View {
    @EnvironmentObject private var model: AppModel
    let removal: RoutingRemoval

    var body: some View {
        HStack(spacing: 14) {
            Text(L("已删除“%@”", removal.name)).font(.system(size: 13)).lineLimit(1).truncationMode(.middle)
            Button { model.undoRemoval() } label: {
                Text(L("撤销")).font(.system(size: 13, weight: .semibold))
                    .padding(.horizontal, 12)
                    .frame(height: 26)
                    .background(Color.weavePaper.opacity(0.16), in: Capsule())
                    .contentShape(Capsule())
            }
            .buttonStyle(WeaveTapFeedback())
            .keyboardShortcut("z", modifiers: .command)
        }
        .foregroundStyle(Color.weavePaper)
        .padding(.leading, 18)
        .padding(.trailing, 7)
        .frame(height: 40)
        .background(Color.weaveInk, in: Capsule())
        .frame(maxWidth: 460)
        .padding(.bottom, 20)
        .transition(.move(edge: .bottom).combined(with: .opacity))
        .accessibilityElement(children: .contain)
    }
}

/// A small page-owned cache of program icons, for the rules and for the list of connections, which is
/// drawn anew every second. Discarded when the page is hidden or the main window is retired.
@MainActor
final class ApplicationRuleIconCache: ObservableObject {
    private static let capacity = 32
    private let load: @MainActor (String) -> NSImage
    private var images: [String: NSImage] = [:]
    private var recency: [String] = []

    init(load: @escaping @MainActor (String) -> NSImage = ApplicationRuleIconCache.small) {
        self.load = load
    }

    /// The system hands out every size of an icon up to the largest; a row shows 26 points of it.
    static func small(_ path: String) -> NSImage {
        let size = NSSize(width: 26, height: 26)
        return autoreleasepool {
            let icon = NSWorkspace.shared.icon(forFile: path)
            guard let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 52, pixelsHigh: 52, bitsPerSample: 8,
                                                samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB,
                                                bytesPerRow: 0, bitsPerPixel: 0) else { return icon }
            // Before the context is made, which takes its two pixels to the point from this.
            bitmap.size = size
            guard let context = NSGraphicsContext(bitmapImageRep: bitmap) else { return icon }
            NSGraphicsContext.saveGraphicsState()
            NSGraphicsContext.current = context
            icon.draw(in: NSRect(origin: .zero, size: size))
            NSGraphicsContext.restoreGraphicsState()
            let image = NSImage(size: size)
            image.addRepresentation(bitmap)
            return image
        }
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
            SheetChoice(title: "类型") {
                WeaveMenu(label: "类型", values: LocalRule.Kind.allCases, selected: kind, title: { L($0.title) }) {
                    kind = $0
                    problem = nil
                }
            }
            SheetField(prompt: example, text: $value, monospaced: true)
            if kind == .expression {
                Text(L("用 | 表示“或”、& 表示“且”、! 表示“非”，可加括号；支持域名、*.域名、tcp、udp、port:443"))
                    .font(.system(size: 12))
                    .foregroundStyle(Color.weaveMuted)
            }
            if takesQualifiers {
                HStack(spacing: 10) {
                    SheetField(prompt: L("仅限端口（可选）"), text: $port, monospaced: true)
                    WeaveMenu(label: "协议", values: ["", "tcp", "udp"], selected: transport,
                              title: { $0.isEmpty ? "TCP + UDP" : $0.uppercased() }) { transport = $0 }
                }
            }
            SheetChoice(title: "有效期") {
                WeaveMenu(label: "有效期", values: [0, 60, 1440], selected: lifetime,
                          title: { L($0 == 0 ? "一直" : $0 == 60 ? "1 小时" : "1 天") }) { lifetime = $0 }
            }
            SheetChoice(title: "出口") { ExitPicker(choice: exit) { exit = $0 } }
            if let problem {
                Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError)
            }
            HStack {
                Spacer()
                Button(L("添加"), action: save)
                    .buttonStyle(.weavePrimary)
                    .keyboardShortcut(.defaultAction)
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
        WeaveRow("pin", "Hosts 与域名 DNS", subtitle: "给域名固定地址，或指定解析它的 DNS 服务器") {
            WeaveIconButton(symbol: "plus", label: "添加") { adding = true }
        }
        .sheet(isPresented: $adding) { OverrideSheet().environmentObject(model) }
        ForEach(model.routing.hosts) { item in
            WeaveRow(title: item.domain, subtitle: item.value, verbatim: true, nested: true) {
                Image(systemName: "pin")
            } trailing: {
                WeaveIconButton(symbol: "trash", label: "删除", destructive: true) {
                    model.removeFromRouting(item.domain) { $0.hosts.removeAll { $0.id == item.id } }
                }
            }
        }
        ForEach(model.routing.dnsRules) { item in
            WeaveRow(title: item.domain, subtitle: "DNS · " + item.value, verbatim: true, nested: true) {
                Image(systemName: "magnifyingglass")
            } trailing: {
                WeaveIconButton(symbol: "trash", label: "删除", destructive: true) {
                    model.removeFromRouting(item.domain) { $0.dnsRules.removeAll { $0.id == item.id } }
                }
            }
        }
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
            if let problem { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            HStack {
                Spacer()
                Button(L("添加"), action: save)
                    .buttonStyle(.weavePrimary)
                    .keyboardShortcut(.defaultAction)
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
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var query = ""
    @State private var result: RouteExplanation?
    @State private var asked: Question?

    /// What is being looked up, with the settings it was asked under.
    private struct Question: Equatable {
        let id = UUID()
        let host: String
    }

    var body: some View {
        WeaveGroup {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass").foregroundStyle(Color.weaveMuted).frame(width: 26)
                TextField(L("输入域名或 IP，看它走哪个出口"), text: $query)
                    .textFieldStyle(.plain)
                    .font(.system(size: 13))
                    .frame(height: 40)
                    .onSubmit(run)
                if asked != nil { ProgressView().controlSize(.small) }
                Button(L("测试"), action: run).disabled(query.trimmingCharacters(in: .whitespaces).isEmpty)
            }
            if let result {
                HStack(spacing: 13) {
                    Text(result.reason).foregroundStyle(Color.weaveMuted).padding(.leading, 39)
                    WeaveThread().frame(minWidth: 16)
                    Text(result.exitName ?? result.exit.map(model.exitTitle) ?? L("按地理库判断")).fontWeight(.medium)
                }
                .font(.system(size: 13))
                .foregroundStyle(Color.weaveInk)
                .frame(minHeight: 34)
                .transition(.opacity)
            }
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.25), value: result)
        .onChange(of: model.routing) {
            result = nil
            asked = nil
        }
        .onChange(of: query) { _, text in if text.isEmpty { result = nil } }
        .task(id: asked) {
            guard let question = asked else { return }
            // Rule sets and the built-in lists are read from disk, tens of thousands of lines of them.
            let settings = model.routing, packs = model.policyPacks, override = model.configOverride.active
            let store = model.ruleStore
            let found = await Task.detached(priority: .userInitiated) {
                var entries: [UUID: [String]] = [:]
                for set in settings.ruleSets where set.enabled { entries[set.id] = store.load(set.id) }
                return RouteExplanation.explain(question.host, settings: settings, ruleEntries: entries, catalog: ServiceCatalog.bundled,
                                                lists: .bundled, policy: PolicyPack.activeRules(packs),
                                                configOverride: override.flatMap { try? OverrideDocument.read($0) })
            }.value
            guard !Task.isCancelled, asked == question else { return }
            result = found
            asked = nil
        }
    }

    private func run() {
        let host = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !host.isEmpty else { return }
        asked = Question(host: host)
    }
}
