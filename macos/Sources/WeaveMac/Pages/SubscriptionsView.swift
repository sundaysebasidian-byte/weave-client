import SwiftUI
import WeaveCoreRuntime
import WeaveImport

struct SubscriptionsView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let addSubscription: () -> Void
    @State private var editing: MacSubscription?
    @State private var browsing: MacSubscription?
    @State private var removing: MacSubscription?
    @State private var configuring: MacSubscription?

    var body: some View {
        WeavePage {
            if model.subscriptions.isEmpty {
                PageHeader(title: "订阅")
                WeaveMoment(stage: .idle, title: L("还没有订阅"), detail: L("链接、二维码或配置文件都可以")) {
                    Button(L("添加订阅"), action: addSubscription).buttonStyle(.weaveLarge)
                }
                .modifier(OnPaper())
                .padding(.top, 24)
            } else {
                PageHeader(title: "订阅") {
                    Button(action: addSubscription) { Label(L("添加"), systemImage: "plus") }
                        .buttonStyle(.weavePrimary)
                }
                // Above the cards: below them it would be out of sight in a long list.
                importNote
                LazyVStack(spacing: 12) {
                    ForEach(model.subscriptions) { card($0) }
                }
                if model.subscriptions.contains(where: \.isRemote) {
                    WeaveGroup {
                        WeaveRow("clock.arrow.circlepath", "自动更新") {
                            WeaveMenu(label: "自动更新订阅", values: AppPreferences.updateChoices, selected: model.preferences.updateHours,
                                      title: cadence) { model.preferences.updateHours = $0 }
                        }
                    }
                }
            }
            if model.subscriptions.isEmpty { importNote }
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.28), value: model.subscriptions.map(\.id))
        .animation(reduceMotion ? nil : .snappy(duration: 0.28), value: model.directImportMessage)
        .sheet(item: $editing) { SubscriptionEditorSheet(subscription: $0).environmentObject(model) }
        .sheet(item: $browsing) { NodeSheet(subscription: $0).environmentObject(model) }
        .sheet(item: $configuring) { SubscriptionOptionsSheet(subscription: $0).environmentObject(model) }
        .confirmationDialog(L("永久删除订阅"), isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            presenting: removing) { subscription in
            Button(L("删除"), role: .destructive) { model.vault.remove(subscription) }
        } message: { subscription in
            Text("\(subscription.name)\n\(L("指向它的分流规则会被阻止，直到重新选择出口。"))")
        }
    }

    /// News leaves by itself; something that went wrong, or a list of skipped nodes, waits to be read.
    @ViewBuilder private var importNote: some View {
        let message = model.directImportMessage
        if !message.isEmpty {
            SheetNote(text: L(message), failed: model.directImportOutcome == .failed, done: model.directImportOutcome == .done)
                .transition(.opacity)
                .task(id: message) {
                    guard model.directImportOutcome == .done, !message.contains("\n"),
                          (try? await Task.sleep(for: .seconds(6))) != nil, model.directImportMessage == message else { return }
                    model.resetDirectImportMessage()
                }
        }
    }

    private func card(_ subscription: MacSubscription) -> some View {
        let chosen = model.selectedSubscriptionID == subscription.id
        return VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 14) {
                Button { model.selectSubscription(subscription.id) } label: {
                    Image(systemName: chosen ? "checkmark" : "square.stack.3d.up")
                        .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                        .font(.system(size: 15, weight: chosen ? .semibold : .regular))
                        .foregroundStyle(chosen ? Color.weaveAccent : .weaveMuted)
                        .frame(width: 38, height: 38)
                        .weaveHover(radius: 11, resting: chosen ? .weaveSelection : .weaveHover)
                }
                .buttonStyle(WeaveTapFeedback())
                .help(L("使用这个订阅"))
                .accessibilityLabel(L("使用这个订阅"))
                .accessibilityAddTraits(chosen ? .isSelected : [])
                VStack(alignment: .leading, spacing: 3) {
                    Text(subscription.name).font(.system(size: 15, weight: .semibold)).foregroundStyle(Color.weaveInk)
                    Text(summary(subscription)).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                }
                .lineLimit(1)
                Spacer(minLength: 8)
                HStack(spacing: 2) {
                    WeaveIconButton(symbol: "list.bullet", label: "节点") { browsing = subscription }
                    if model.refreshingSubscriptionID == subscription.id {
                        ProgressView().controlSize(.small).frame(width: 30, height: 30)
                    } else if subscription.isRemote {
                        WeaveIconButton(symbol: "arrow.clockwise", label: "刷新 HTTPS 订阅") { model.refreshSubscription(subscription) }
                            .disabled(model.refreshingSubscriptionID != nil)
                    }
                    WeaveIconMenu(symbol: "ellipsis", label: "更多") {
                        Button(L("订阅设置")) { configuring = subscription }
                        Button(L("编辑订阅")) { editing = subscription }
                        Divider()
                        Button(L("永久删除订阅"), role: .destructive) { removing = subscription }
                    }
                }
            }
            if let usage = subscription.usage, usage.total > 0 || usage.used > 0 || usage.expire != nil { usageLine(usage) }
            if let note = subscription.updateNote { SheetNote(text: L(note), failed: true) }
        }
        .padding(16)
        .contentShape(Rectangle())
        .onTapGesture { browsing = subscription }
        // The whole card opens its nodes, so it answers the pointer like everything else that can be pressed.
        .weaveHover(radius: 16)
        .weaveRaised(radius: 16)
    }

    private var locale: Locale { Locale(identifier: Localization.current.rawValue) }

    private func summary(_ subscription: MacSubscription) -> String {
        let updated = subscription.updatedAt.formatted(Date.FormatStyle(date: .abbreviated, time: .shortened, locale: locale))
        return "\(L("%@ 个节点", model.nodeCount(of: subscription))) · \(updated)"
    }

    private func usageLine(_ usage: SubscriptionUsage) -> some View {
        var used = ""
        if usage.total > 0 {
            used = L("已用 %@ / %@", Bytes.text(UInt64(max(0, usage.used))), Bytes.text(UInt64(max(0, usage.total))))
        } else if usage.used > 0 {
            used = L("已用 %@", Bytes.text(UInt64(max(0, usage.used))))
        }
        var expires = "", soon = false
        if let expire = usage.expire {
            let date = Date(timeIntervalSince1970: TimeInterval(expire))
            expires = L("到期 %@", date.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, locale: locale)))
            soon = date.timeIntervalSinceNow < 7 * 86400
        }
        let full = usage.total > 0 && usage.used >= usage.total / 10 * 9
        return VStack(spacing: 7) {
            if usage.total > 0 {
                WeaveBar(fraction: Double(usage.used) / Double(usage.total), color: full ? .weaveError : .weaveAccent)
            }
            HStack {
                Text(used).foregroundStyle(full ? Color.weaveError : .weaveMuted)
                Spacer()
                Text(expires).foregroundStyle(soon ? Color.weaveError : .weaveMuted)
            }
            .font(.system(size: 11))
            .monospacedDigit()
        }
    }

    private func cadence(_ hours: Int) -> String {
        switch hours {
        case 0: L("从不")
        case 168: L("每 7 天")
        default: L("每 %@ 小时", hours)
        }
    }
}

/// One subscription's update and filter choices, and going back to the content before an update.
struct SubscriptionOptionsSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let subscription: MacSubscription
    @State private var hours = -1
    @State private var userAgent = ""
    @State private var words = ""
    @State private var limit = ""
    @State private var merge = false
    @State private var problem = ""

    private var current: MacSubscription { model.subscriptions.first { $0.id == subscription.id } ?? subscription }

    var body: some View {
        SheetFrame(title: subscription.name, verbatim: true, width: 440) {
            if current.isRemote {
                SheetChoice(title: "自动更新") {
                    WeaveMenu(label: "自动更新", values: [-1, 0, 6, 24, 168], selected: hours, title: { hours in
                        switch hours {
                        case -1: L("跟随全局设置")
                        case 0: L("从不")
                        case 168: L("每 7 天")
                        default: L("每 %@ 小时", hours)
                        }
                    }) { hours = $0 }
                }
                field("User-Agent（留空用默认）", $userAgent)
            }
            field("隐藏名称含这些词的节点（逗号分隔）", $words)
            field("隐藏倍率高于此值的节点（留空不限）", $limit)
            SheetChoice(title: "合并配置完全相同的节点") { Toggle(L("合并配置完全相同的节点"), isOn: $merge).labelsHidden() }
            if !current.settings.hidden.isEmpty {
                Button(L("恢复 %@ 个手动隐藏的节点", current.settings.hidden.count)) {
                    save { $0.hidden = [] }
                }
            }
            if !problem.isEmpty { Text(L(problem)).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            HStack {
                if current.canGoBack {
                    Button(L("回退到更新前")) {
                        do {
                            try model.vault.rollback(subscription.id)
                            dismiss()
                        } catch { problem = describe(error) }
                    }
                }
                Spacer()
                Button(L("保存"), action: apply).buttonStyle(.weavePrimary).keyboardShortcut(.defaultAction)
            }
        }
        .onAppear {
            let options = current.settings
            hours = options.updateHours ?? -1
            userAgent = options.userAgent
            words = options.hiddenWords.joined(separator: ", ")
            limit = options.maxMultiplier.map { $0.formatted(.number.grouping(.never).locale(Locale(identifier: "en_US_POSIX"))) } ?? ""
            merge = options.mergeDuplicates
        }
    }

    private func field(_ title: String, _ text: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(L(title)).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
            TextField("", text: text).accessibilityLabel(L(title)).modifier(WeaveFieldStyle(height: 34))
        }
    }

    private func apply() {
        guard let hiddenWords = NodeFilter.words(words) else {
            problem = "过滤词最多 24 个，每个最多 48 个字"
            return
        }
        let trimmed = limit.trimmingCharacters(in: .whitespaces)
        let maximum = Double(trimmed)
        guard trimmed.isEmpty || maximum.map({ $0.isFinite && $0 > 0 }) == true else {
            problem = "倍率请填写大于 0 的数字"
            return
        }
        let agent = userAgent.trimmingCharacters(in: .whitespaces)
        guard SubscriptionOptions.validUserAgent(agent) else {
            problem = "User-Agent 只能包含可打印的英文字符"
            return
        }
        save { options in
            options.updateHours = hours < 0 ? nil : hours
            options.userAgent = agent
            options.hiddenWords = hiddenWords
            options.maxMultiplier = trimmed.isEmpty ? nil : maximum
            options.mergeDuplicates = merge
        }
        if problem.isEmpty { dismiss() }
    }

    private func save(_ change: (inout SubscriptionOptions) -> Void) {
        problem = ""
        do {
            try model.vault.modify(subscription.id) { value in
                var options = value.settings
                change(&options)
                value.options = options == SubscriptionOptions() ? nil : options
            }
        } catch { problem = describe(error) }
    }
}

/// Asks for the sign-in an OpenVPN profile leaves out.
struct ProfileAccountSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var user = ""
    @State private var password = ""

    var body: some View {
        SheetFrame(title: "登录信息", width: 380) {
            SheetNote(text: L("这份 OpenVPN 配置需要用户名和密码"))
            SheetField(prompt: L("用户名"), text: $user)
            SecureField(L("密码"), text: $password).modifier(WeaveFieldStyle())
            HStack {
                Spacer()
                Button(L("导入")) {
                    model.submitAccount(user: user, password: password)
                    dismiss()
                }
                .buttonStyle(.weavePrimary)
                .keyboardShortcut(.defaultAction)
                .disabled(user.isEmpty)
            }
        }
    }
}

/// The subscription's nodes: search, measure through the running session, and pick the exit.
struct NodeSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let subscription: MacSubscription
    @State private var query = ""
    @State private var byDelay = false
    @State private var renaming: String?
    @State private var alias = ""
    @State private var sharing: SharedNode?

    private var names: [String] {
        // Resolve the subscription once per projection, not once per node.
        // Snapshots are local to this main-actor evaluation; no persistent
        // result can retain stale aliases, delay values or actual node names.
        let aliases = current.settings.aliases
        let delays = model.nodeDelays
        return NodeSheetProjection.names(model.nodes(of: subscription.id), query: query,
                                         sortByDelay: byDelay && model.testedSubscriptionID == subscription.id,
                                         label: { aliases[$0] ?? ClashNodeNames.display($0) },
                                         delay: { delays[$0] })
    }

    private var current: MacSubscription { model.subscriptions.first { $0.id == subscription.id } ?? subscription }

    private func label(_ name: String) -> String { current.settings.aliases[name] ?? ClashNodeNames.display(name) }

    var body: some View {
        SheetFrame(title: subscription.name, verbatim: true, width: 500, accessory: {
            HStack(spacing: 8) {
                if model.testingNodes, model.testedSubscriptionID == subscription.id {
                    ProgressView().controlSize(.small)
                    Text("\(model.nodeDelays.count) / \(model.nodes(of: subscription.id).count)")
                        .font(.system(size: 12)).monospacedDigit().foregroundStyle(Color.weaveMuted)
                    Button(L("停止")) { model.cancelNodeTest() }
                } else {
                    if model.testedSubscriptionID == subscription.id, model.nodeDelays.values.contains(0) {
                        Button(L("重测超时节点")) { model.testNodes(of: subscription.id, failedOnly: true) }
                            .disabled(!model.canTest(subscription.id) || model.testingNodes)
                    }
                    Button(L("测速")) {
                        byDelay = true
                        model.testNodes(of: subscription.id)
                    }
                    .buttonStyle(.weavePrimary)
                    .disabled(!model.canTest(subscription.id) || model.testingNodes)
                }
            }
        }, content: {
            if !model.canTest(subscription.id) {
                Text(L("连接并使用这个订阅后可以测速")).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
            }
            SheetField(prompt: L("搜索节点"), text: $query)
            ScrollView {
                LazyVStack(spacing: 3) {
                    node(nil)
                    let matches = names
                    if matches.isEmpty, !query.isEmpty { Text(L("没有匹配的节点")).foregroundStyle(Color.weaveMuted) }
                    ForEach(matches, id: \.self) { node($0) }
                }
            }
            .frame(height: 400)
        })
        .alert(L("重命名"), isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField(L("节点名称"), text: $alias)
            Button(L("保存")) {
                guard let name = renaming else { return }
                let text = String(alias.trimmingCharacters(in: .whitespacesAndNewlines).prefix(80))
                change { $0.aliases[name] = text.isEmpty || text == ClashNodeNames.display(name) ? nil : text }
            }
            Button(L("取消"), role: .cancel) {}
        }
        .sheet(item: $sharing) { NodeShareSheet(node: $0) }
    }

    private func node(_ name: String?) -> some View {
        let selected = model.routing.mainGroup == nil && model.selectedSubscriptionID == subscription.id && model.selectedNodeName == name
        let presentationLabel = name.map(label)
        return Button {
            model.selectSubscription(subscription.id)
            model.selectNode(name)
        } label: {
            HStack(spacing: 10) {
                NodeMark(code: presentationLabel.flatMap(ExitMonogram.of), automatic: name == nil)
                Text(presentationLabel ?? L("自动选择"))
                    .font(.system(size: 13))
                    .lineLimit(1)
                Spacer()
                if let name, model.testedSubscriptionID == subscription.id, let delay = model.nodeDelays[name] {
                    Text(delay == 0 ? L("超时") : "\(delay) ms")
                        .font(.system(size: 12, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(delay == 0 || delay >= 500 ? Color.weaveError
                                         : delay < 200 ? Color.weaveGood : Color.weaveMuted)
                }
            }
            .foregroundStyle(Color.weaveInk)
            .padding(.horizontal, 10)
            .frame(minHeight: 38)
            .weaveHover(radius: 10, resting: selected ? .weaveSelection : .clear)
            .contentShape(Rectangle())
        }
        .buttonStyle(WeaveTapFeedback())
        .accessibilityAddTraits(selected ? .isSelected : [])
        .contextMenu {
            if let name {
                Button(L("重命名")) {
                    alias = label(name)
                    renaming = name
                }
                Button(L("隐藏这个节点")) { change { $0.hidden.insert(name) } }
                Button(L("分享")) { sharing = SharedNode(name: label(name), node: name, content: current.content) }
            }
        }
    }

    private func change(_ edit: (inout SubscriptionOptions) -> Void) {
        try? model.vault.modify(subscription.id) { value in
            var options = value.settings
            edit(&options)
            value.options = options == SubscriptionOptions() ? nil : options
        }
    }
}

/// Stateless node-sheet projection. Stable order and the original localised
/// search are preserved, but resolve each retained delay once rather than at
/// every comparison during sorting. The source names remain the action keys.
enum NodeSheetProjection {
    private struct Ranked {
        let sourceIndex: Int
        let name: String
        let rank: UInt32
    }

    static func names(_ source: [String], query: String, sortByDelay: Bool,
                      label: (String) -> String, delay: (String) -> UInt32?) -> [String] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        var matches = source
        if !trimmed.isEmpty {
            matches = matches.filter { label($0).localizedCaseInsensitiveContains(trimmed) }
        }
        guard sortByDelay else { return matches }
        var ranked: [Ranked] = []
        ranked.reserveCapacity(matches.count)
        for (index, name) in matches.enumerated() {
            let rank: UInt32
            if let measured = delay(name), measured > 0 {
                rank = measured
            } else {
                rank = UInt32.max
            }
            ranked.append(Ranked(sourceIndex: index, name: name, rank: rank))
        }
        ranked.sort { (a: Ranked, b: Ranked) -> Bool in
            if a.rank == b.rank { return a.sourceIndex < b.sourceIndex }
            return a.rank < b.rank
        }
        return ranked.map { row in row.name }
    }
}

/// The region a node's name gives, or a dot when it names none.
private struct NodeMark: View {
    let code: String?
    let automatic: Bool

    var body: some View {
        Group {
            if automatic { Image(systemName: "sparkles").font(.system(size: 11)) }
            else if let code { Text(code).font(.system(size: 10, weight: .semibold)) }
            else { Circle().frame(width: 4, height: 4) }
        }
        .foregroundStyle(Color.weaveMuted)
        .frame(width: 26, height: 26)
        .background(Color.weaveHover, in: Circle())
        .accessibilityHidden(true)
    }
}
