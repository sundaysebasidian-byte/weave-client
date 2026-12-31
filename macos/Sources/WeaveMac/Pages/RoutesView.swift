import AppKit
import SwiftUI
import UniformTypeIdentifiers

/// Android's routing page: mode, per-app exits, overseas services, local rules, mainland direct.
struct RoutesView: View {
    @EnvironmentObject private var model: AppModel
    @State private var addingRule = false

    var body: some View {
        WeavePage {
            PageHeader(title: "分流") {
                WeaveSegments(values: RoutingSettings.Mode.allCases, title: \.title, selected: model.routing.mode) { mode in
                    model.updateRouting { $0.mode = mode }
                }
            }
            if model.routing.mode != .rule {
                Text(L(model.routing.mode == .global ? "全局模式下所有流量走默认出口，以下规则暂不生效"
                       : "直连模式下所有流量不经过代理，以下规则暂不生效"))
                    .font(.system(size: 13))
                    .foregroundStyle(Color.weaveMuted)
            }
            Group {
                apps
                services
                rules
                WeaveGroup {
                    WeaveRow("globe.asia.australia", "国内智能直连", subtitle: "国内域名和 IP 不经过代理") {
                        Toggle("", isOn: Binding(get: { model.routing.cnDirect },
                                                 set: { value in model.updateRouting { $0.cnDirect = value } }))
                            .toggleStyle(.switch)
                            .labelsHidden()
                    }
                }
            }
            .opacity(model.routing.mode == .rule ? 1 : 0.5)
        }
        .sheet(isPresented: $addingRule) { LocalRuleSheet().environmentObject(model) }
    }

    private var apps: some View {
        WeaveGroup(title: "应用", action: ("添加应用", addApps)) {
            if model.routing.apps.isEmpty { WeaveEmpty(text: "给某个应用单独指定出口，例如让浏览器走指定节点") }
            ForEach(model.routing.apps) { rule in
                WeaveRow(title: rule.name, verbatim: true) {
                    Image(nsImage: NSWorkspace.shared.icon(forFile: rule.path)).resizable()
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
        WeaveGroup(title: "本地域名 / IP", action: ("添加规则", { addingRule = true })) {
            if model.routing.rules.isEmpty { WeaveEmpty(text: "按域名或 IP 网段指定出口，优先于服务分类和国内直连") }
            ForEach(model.routing.rules) { rule in
                WeaveRow(title: rule.value, subtitle: L(rule.kind.title), verbatim: true) {
                    Image(systemName: rule.kind == .cidr ? "number" : "link")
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

private struct LocalRuleSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var kind = LocalRule.Kind.suffix
    @State private var value = ""
    @State private var exit = ExitChoice.main
    @State private var problem: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(L("添加规则")).font(.system(size: 21, weight: .semibold)).foregroundStyle(Color.weaveInk)
            WeaveSegments(values: LocalRule.Kind.allCases, title: \.title, selected: kind) { kind = $0; problem = nil }
            TextField(kind == .cidr ? "203.0.113.0/24" : kind == .keyword ? "google" : "example.com", text: $value)
                .textFieldStyle(.plain)
                .font(.system(size: 13, design: .monospaced))
                .padding(.horizontal, 12)
                .frame(height: 38)
                .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 12))
                .onSubmit(save)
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
        .padding(22)
        .frame(width: 460)
        .background(Color.weavePaper)
    }

    private func save() {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if let issue = LocalRule.problem(kind, trimmed) {
            problem = issue
            return
        }
        model.updateRouting { $0.rules.append(LocalRule(kind: kind, value: kind == .cidr ? trimmed : trimmed.lowercased(), exit: exit)) }
        dismiss()
    }
}
