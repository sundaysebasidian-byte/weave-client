import AppKit
import SwiftUI
import UniformTypeIdentifiers
import WeaveCoreRuntime
import WeaveCoreBroker
import WeaveImport

// MARK: Policy groups

struct GroupsSection: View {
    @EnvironmentObject private var model: AppModel
    @State private var editing: CustomGroup?

    var body: some View {
        WeaveRow("point.3.connected.trianglepath.dotted", "策略组", subtitle: "把任意订阅的节点编成一组当作出口，也可以设置链式代理") {
            WeaveIconButton(symbol: "plus", label: "新建策略组") { editing = CustomGroup(name: "") }
        }
        .sheet(item: $editing) { GroupSheet(group: $0).environmentObject(model) }
        ForEach(model.routing.groups) { group in
            WeaveRow(title: group.name, subtitle: summary(group), verbatim: true, nested: true) {
                Image(systemName: group.entry == nil ? "square.stack.3d.up" : "link")
            } trailing: {
                let main = model.routing.mainGroup == group.id
                Button { model.setMainGroup(main ? nil : group.id) } label: {
                    Text(L(main ? "默认出口" : "设为默认"))
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(main ? Color.weaveInk : Color.weaveMuted)
                        .padding(.horizontal, 10)
                        .frame(height: 28)
                        .weaveHover(radius: 9, resting: main ? .weaveSelection : .clear)
                }
                .buttonStyle(WeaveTapFeedback())
                WeaveIconButton(symbol: "slider.horizontal.3", label: "编辑") { editing = group }
                WeaveIconButton(symbol: "trash", label: "删除", destructive: true) { model.removeGroup(group.id) }
                    .disabled(model.routing.groupInUse(group.id))
                    .help(L(model.routing.groupInUse(group.id) ? "策略组仍被引用，请先更换出口" : "删除"))
            }
        }
    }

    private func summary(_ group: CustomGroup) -> String {
        let count = group.resolve(model.allNodes).count
        var parts = [L(group.strategy.title), L("%@ 个节点", count)]
        if group.entry != nil { parts.append(L("链式 %@ 跳", group.hops.count + 1)) }
        if !model.nodeCacheLoading, !group.usable(model.allNodes) { parts.append(L("策略组里还没有可用节点")) }
        return parts.joined(separator: " · ")
    }
}

private struct GroupSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State var group: CustomGroup
    @State private var byWords: Bool?
    @State private var query = ""
    @State private var problem: String?

    private var filtering: Bool { byWords ?? (group.filter != nil) }

    var body: some View {
        SheetFrame(title: "策略组", width: 520) {
            SheetField(prompt: L("名称"), text: $group.name)
            WeaveSegments(values: CustomGroup.Strategy.allCases, title: \.title, selected: group.strategy) { group.strategy = $0 }
            WeaveSegments(values: [false, true], title: { $0 ? "按关键词" : "逐个选择" }, selected: filtering) { words in
                byWords = words
                if words, group.filter == nil, let first = model.subscriptions.first {
                    group.filter = CustomGroup.Filter(subscription: first.id)
                }
            }
            if filtering { filter } else { members }
            if group.strategy == .manual { manual }
            chain
            if let problem { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            HStack {
                Spacer()
                Button(L("保存"), action: save)
                    .buttonStyle(.weavePrimary)
                    .keyboardShortcut(.defaultAction)
            }
        }
    }

    private var members: some View {
        VStack(alignment: .leading, spacing: 8) {
            SheetField(prompt: L("搜索节点"), text: $query)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 2) {
                    ForEach(model.subscriptions) { subscription in
                        Text(subscription.name)
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(Color.weaveMuted)
                            .padding(.top, 6)
                        ForEach(visible(subscription.id), id: \.self) { name in
                            row(NodeRef(subscription: subscription.id, node: name))
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(height: 190)
            Text(L("已选 %@ 个节点", group.members.count)).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
        }
    }

    private func visible(_ id: UUID) -> [String] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let all = model.nodes(of: id)
        guard !trimmed.isEmpty else { return all }
        return all.filter { ClashNodeNames.display($0).localizedCaseInsensitiveContains(trimmed) }
    }

    private func row(_ reference: NodeRef) -> some View {
        let chosen = group.members.contains(reference)
        return Button {
            if chosen { group.members.removeAll { $0 == reference } } else { group.members.append(reference) }
        } label: {
            HStack(spacing: 8) {
                Image(systemName: chosen ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(chosen ? Color.weaveAccent : Color.weaveMuted)
                Text(ClashNodeNames.display(reference.node)).font(.system(size: 13)).lineLimit(1)
                Spacer()
            }
            .foregroundStyle(Color.weaveInk)
            .frame(height: 26)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private var filter: some View {
        VStack(alignment: .leading, spacing: 8) {
            SheetChoice(title: "订阅") {
                WeaveMenu(label: "订阅", values: model.subscriptions.map(\.id), selected: group.filter?.subscription ?? UUID(),
                          title: { id in model.subscriptions.first { $0.id == id }?.name ?? L("请选择") }) { group.filter?.subscription = $0 }
            }
            SheetField(prompt: L("包含（用逗号分隔，留空为全部）"), text: Binding(
                get: { group.filter?.include ?? "" }, set: { group.filter?.include = $0 }))
            SheetField(prompt: L("排除（用逗号分隔）"), text: Binding(
                get: { group.filter?.exclude ?? "" }, set: { group.filter?.exclude = $0 }))
            Text(L("当前匹配 %@ 个节点，订阅更新后自动跟随", min(group.availableMembers(model.allNodes).count, RoutingPlan.maxGroupMembers)))
                .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
        }
    }

    private var manual: some View {
        var candidate = group
        if !filtering { candidate.filter = nil }
        let available = candidate.availableMembers(model.allNodes)
        var found = Array(available.prefix(RoutingPlan.maxGroupMembers))
        if let selected = group.selected, available.contains(selected), !found.contains(selected) {
            if found.count == RoutingPlan.maxGroupMembers { found.removeLast() }
            found.insert(selected, at: 0)
        }
        let missing = group.selected.map { !available.contains($0) } ?? false
        return VStack(alignment: .leading, spacing: 6) {
            SheetChoice(title: "使用的节点") {
                WeaveMenu(label: "使用的节点", values: [nil] + found.map(Optional.some), selected: group.selected, title: { node in
                    guard let node else { return L("第一个可用节点") }
                    let name = ClashNodeNames.display(node.node)
                    return missing && node == group.selected ? L("不可用：%@", name) : name
                }) { group.selected = $0 }
            }
            if missing {
                Text(L("固定节点不可用；选择新节点或第一个可用节点。"))
                    .font(.system(size: 12)).foregroundStyle(Color.weaveError)
            }
        }
    }

    private var chain: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(L("链式代理")).font(.system(size: 13, weight: .semibold)).foregroundStyle(Color.weaveInk)
                Spacer()
                nodeMenu(group.entry.map { ClashNodeNames.display($0.node) } ?? L("不使用"), none: true) { picked in
                    group.entry = picked
                    if picked == nil { group.via = [] } else { group.via.removeAll { $0 == picked } }
                }
            }
            if group.entry != nil {
                ForEach(Array(group.via.enumerated()), id: \.offset) { offset, hop in
                    HStack {
                        Text(L("中转 %@", offset + 1)).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                        Spacer()
                        Text(ClashNodeNames.display(hop.node)).font(.system(size: 13)).lineLimit(1)
                        WeaveIconButton(symbol: "xmark", label: "删除") { group.via.remove(at: offset) }
                    }
                }
                if group.via.count < CustomGroup.maxVia {
                    HStack {
                        Text(L("添加中转节点")).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                        Spacer()
                        nodeMenu(L("添加"), none: false) { picked in
                            if let picked, picked != group.entry, !group.via.contains(picked) { group.via.append(picked) }
                        }
                    }
                }
                Text(L("连接顺序：入口节点 → 中转 → 组内节点"))
                    .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
            }
        }
    }

    private func nodeMenu(_ title: String, none: Bool, pick: @escaping (NodeRef?) -> Void) -> some View {
        Menu {
            if none { Button(L("不使用")) { pick(nil) } }
            ForEach(model.subscriptions) { subscription in
                Menu(subscription.name) {
                    ForEach(model.nodes(of: subscription.id), id: \.self) { name in
                        Button(ClashNodeNames.display(name)) { pick(NodeRef(subscription: subscription.id, node: name)) }
                    }
                }
            }
        } label: {
            AtMost(width: 260) { WeaveChip(text: title) }
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .menuIndicator(.hidden)
        .fixedSize()
    }

    private func save() {
        var saved = group
        saved.name = String(saved.name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(40))
        if filtering { saved.members = [] } else { saved.filter = nil }
        guard !saved.name.isEmpty else {
            problem = L("请填写名称")
            return
        }
        if saved.strategy == .manual, let fixed = saved.selected,
           !saved.availableMembers(model.allNodes).contains(fixed) {
            problem = L("固定节点不可用；选择新节点或第一个可用节点。")
            return
        }
        guard saved.usable(model.allNodes) else {
            problem = L("策略组里还没有可用节点")
            return
        }
        model.saveGroup(saved)
        dismiss()
    }
}

// MARK: Remote rule sets and Clash import

struct RuleSetsSection: View {
    @EnvironmentObject private var model: AppModel
    @State private var adding = false
    @State private var importing = false

    var body: some View {
        WeaveRow("list.bullet.rectangle", "远程规则集", subtitle: "订阅一个 HTTPS 规则列表，优先级在本地规则之后") {
            WeaveIconMenu(symbol: "plus", label: "添加规则集") {
                Button(L("添加规则集"), systemImage: "link") { adding = true }
                Button(L("从 Clash 配置导入规则"), systemImage: "square.and.arrow.down") { importing = true }
            }
        }
        .sheet(isPresented: $adding) { RuleSetSheet().environmentObject(model) }
        .sheet(isPresented: $importing) { ClashImportSheet().environmentObject(model) }
        ForEach(model.routing.ruleSets) { set in
            WeaveRow(title: set.name, subtitle: summary(set), verbatim: true, nested: true) {
                Image(systemName: "list.bullet.rectangle")
            } trailing: {
                ExitPicker(choice: set.exit) { exit in update(set) { $0.exit = exit } }
                Toggle("", isOn: Binding(get: { set.enabled }, set: { value in update(set) { $0.enabled = value } }))
                    .toggleStyle(.switch)
                    .controlSize(.mini)
                    .labelsHidden()
                if model.refreshingRuleSets.contains(set.id) {
                    ProgressView().controlSize(.small).frame(width: 30, height: 30)
                } else {
                    WeaveIconButton(symbol: "arrow.clockwise", label: "更新") {
                        Task { await model.refreshRuleSet(set.id) }
                    }
                }
                WeaveIconButton(symbol: "trash", label: "删除", destructive: true) { model.removeRuleSet(set.id) }
            }
        }
        if !model.ruleSetMessage.isEmpty, !adding {
            Text(model.ruleSetMessage).font(.system(size: 12)).foregroundStyle(Color.weaveError)
        }
    }

    private func summary(_ set: RemoteRuleSet) -> String {
        var parts = [L(RemoteRuleSet.title(set.behavior)), L("%@ 条", set.count)]
        if let date = set.updatedAt { parts.append(date.formatted(date: .abbreviated, time: .shortened)) }
        return parts.joined(separator: " · ")
    }

    private func update(_ set: RemoteRuleSet, _ change: @escaping (inout RemoteRuleSet) -> Void) {
        model.updateRouting { settings in
            guard let index = settings.ruleSets.firstIndex(where: { $0.id == set.id }) else { return }
            change(&settings.ruleSets[index])
        }
    }
}

private struct RuleSetSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var url = ""
    @State private var behavior = RuleSets.Behavior.domain
    @State private var exit = ExitChoice.main
    @State private var busy = false

    var body: some View {
        SheetFrame(title: "添加规则集") {
            SheetField(prompt: L("名称"), text: $name)
            SheetField(prompt: "https://", text: $url, monospaced: true)
            WeaveSegments(values: RuleSets.Behavior.allCases, title: { RemoteRuleSet.title($0) }, selected: behavior) { behavior = $0 }
            SheetChoice(title: "出口") { ExitPicker(choice: exit) { exit = $0 } }
            if !model.ruleSetMessage.isEmpty {
                Text(model.ruleSetMessage).font(.system(size: 12)).foregroundStyle(Color.weaveError)
            }
            HStack {
                if busy { ProgressView().controlSize(.small) }
                Spacer()
                Button(L("添加"), action: add)
                    .buttonStyle(.weavePrimary)
                    .keyboardShortcut(.defaultAction)
                    .disabled(busy || url.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
        .onAppear { model.ruleSetMessage = "" }
    }

    private func add() {
        let address = url.trimmingCharacters(in: .whitespacesAndNewlines)
        let title = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let set = RemoteRuleSet(name: title.isEmpty ? (URL(string: address)?.lastPathComponent ?? address) : String(title.prefix(80)),
                                url: address, behavior: behavior, exit: exit)
        busy = true
        Task {
            let added = await model.addRuleSet(set)
            busy = false
            if added { dismiss() }
        }
    }
}

private struct ClashImportSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var url = ""
    @State private var busy = false
    @State private var problem: String?

    var body: some View {
        SheetFrame(title: "从 Clash 配置导入规则") {
            Text(L("走代理的目标统一指向默认出口，导入后可以逐条改"))
                .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
            SheetField(prompt: L("配置的 HTTPS 链接"), text: $url, monospaced: true)
            if let problem { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            if !model.clashImportMessage.isEmpty {
                Text(model.clashImportMessage).font(.system(size: 12)).foregroundStyle(Color.weaveInk)
            }
            HStack {
                Button(L("选择文件"), action: chooseFile).disabled(busy)
                if busy { ProgressView().controlSize(.small) }
                Spacer()
                Button(L("导入"), action: download)
                    .buttonStyle(.weavePrimary)
                    .keyboardShortcut(.defaultAction)
                    .disabled(busy || url.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
        .onAppear { model.clashImportMessage = "" }
    }

    private func run(_ text: @escaping () async throws -> String?) {
        busy = true
        problem = nil
        model.clashImportMessage = ""
        Task {
            defer { busy = false }
            do {
                if let value = try await text() { await model.importClashRules(value) }
            } catch {
                problem = describe(error)
            }
        }
    }

    private func download() {
        let address = url.trimmingCharacters(in: .whitespacesAndNewlines)
        run { [model] in
            try await DirectSubscriptionImporter.fetch(address, hostResolver: model.core.subscriptionHostResolver).text
        }
    }

    private func chooseFile() {
        run { try await DirectSubscriptionImporter.chooseFile()?.text }
    }
}
