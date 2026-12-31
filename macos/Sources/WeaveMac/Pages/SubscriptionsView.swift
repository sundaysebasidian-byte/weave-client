import SwiftUI
import WeaveCoreRuntime
import WeaveImport

struct SubscriptionsView: View {
    @EnvironmentObject private var model: AppModel
    let addSubscription: () -> Void
    @State private var editing: MacSubscription?
    @State private var browsing: MacSubscription?
    @State private var removing: MacSubscription?
    @State private var configuring: MacSubscription?

    var body: some View {
        WeavePage {
            PageHeader(title: "订阅") {
                Button(action: addSubscription) { Label(L("添加订阅"), systemImage: "plus") }
                    .buttonStyle(.weavePrimary)
            }
            if model.subscriptions.contains(where: \.isRemote) {
                HStack(spacing: 8) {
                    Image(systemName: "clock.arrow.circlepath").foregroundStyle(Color.weaveMuted)
                    Text(L("自动更新订阅")).font(.system(size: 13)).foregroundStyle(Color.weaveInk)
                    Spacer()
                    Picker("", selection: Binding(get: { model.preferences.updateHours },
                                                  set: { model.preferences.updateHours = $0 })) {
                        ForEach(AppPreferences.updateChoices, id: \.self) { Text(cadence($0)).tag($0) }
                    }
                    .labelsHidden()
                    .fixedSize()
                }
                .padding(.horizontal, 4)
            }
            WeaveGroup {
                if model.subscriptions.isEmpty { WeaveEmpty(text: "可从链接、二维码图片或配置文件直接导入") }
                ForEach(model.subscriptions) { subscription in
                    row(subscription)
                }
            }
            if !model.directImportMessage.isEmpty {
                Text(L(model.directImportMessage)).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
            }
        }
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

    private func row(_ subscription: MacSubscription) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            WeaveRow(title: subscription.name, subtitle: summary(subscription), verbatim: true) {
                Image(systemName: model.selectedSubscriptionID == subscription.id ? "checkmark.circle.fill" : "square.stack.3d.up")
            } trailing: {
                WeaveIconButton(symbol: "list.bullet", label: "节点") { browsing = subscription }
                if model.refreshingSubscriptionID == subscription.id {
                    ProgressView().controlSize(.small).frame(width: 30, height: 30)
                } else if subscription.isRemote {
                    WeaveIconButton(symbol: "arrow.clockwise", label: "刷新 HTTPS 订阅") { model.refreshSubscription(subscription) }
                        .disabled(model.refreshingSubscriptionID != nil)
                }
                WeaveIconButton(symbol: "slider.horizontal.3", label: "订阅设置") { configuring = subscription }
                WeaveIconButton(symbol: "pencil", label: "编辑订阅") { editing = subscription }
                WeaveIconButton(symbol: "trash", label: "永久删除订阅", destructive: true) { removing = subscription }
            }
            if let usage = subscription.usage { usageLine(usage) }
            if let note = subscription.updateNote {
                Label(L(note), systemImage: "exclamationmark.triangle")
                    .font(.system(size: 11)).foregroundStyle(Color.weaveError)
                    .padding(.leading, 39)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture { browsing = subscription }
    }

    private var locale: Locale { Locale(identifier: Localization.current.rawValue) }

    private func summary(_ subscription: MacSubscription) -> String {
        let updated = subscription.updatedAt.formatted(Date.FormatStyle(date: .abbreviated, time: .shortened, locale: locale))
        return "\(L("%@ 个节点", model.nodeCount(of: subscription))) · \(updated)"
    }

    private func usageLine(_ usage: SubscriptionUsage) -> some View {
        var parts: [String] = []
        if usage.total > 0 {
            parts.append(L("已用 %@ / %@", Bytes.text(UInt64(max(0, usage.used))), Bytes.text(UInt64(max(0, usage.total)))))
        } else if usage.used > 0 {
            parts.append(L("已用 %@", Bytes.text(UInt64(max(0, usage.used)))))
        }
        var soon = false
        if let expire = usage.expire {
            let date = Date(timeIntervalSince1970: TimeInterval(expire))
            parts.append(L("到期 %@", date.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, locale: locale))))
            soon = date.timeIntervalSinceNow < 7 * 86400
        }
        let full = usage.total > 0 && usage.used >= usage.total / 10 * 9
        return HStack(spacing: 8) {
            if usage.total > 0 {
                ProgressView(value: min(1, Double(usage.used) / Double(usage.total)))
                    .frame(width: 90)
                    .tint(full ? Color.weaveError : Color.weaveTeal)
            }
            Text(parts.joined(separator: " · "))
                .font(.system(size: 11))
                .foregroundStyle(soon || full ? Color.weaveError : Color.weaveMuted)
        }
        .padding(.leading, 39)
        .padding(.bottom, 4)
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
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(subscription.name).font(.system(size: 18, weight: .semibold)).foregroundStyle(Color.weaveInk)
                Spacer()
                WeaveIconButton(symbol: "xmark", label: "关闭") { dismiss() }
            }
            if current.isRemote {
                Picker(L("自动更新"), selection: $hours) {
                    Text(L("跟随全局设置")).tag(-1)
                    Text(L("从不")).tag(0)
                    Text(L("每 %@ 小时", 6)).tag(6)
                    Text(L("每 %@ 小时", 24)).tag(24)
                    Text(L("每 7 天")).tag(168)
                }
                field("User-Agent（留空用默认）", $userAgent)
            }
            field("隐藏名称含这些词的节点（逗号分隔）", $words)
            field("隐藏倍率高于此值的节点（留空不限）", $limit)
            Toggle(L("合并配置完全相同的节点"), isOn: $merge)
            if !current.settings.hidden.isEmpty {
                Button(L("恢复 %@ 个手动隐藏的节点", current.settings.hidden.count)) {
                    save { $0.hidden = [] }
                }
            }
            if !problem.isEmpty { Text(L(problem)).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            HStack {
                if current.previous != nil {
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
        .toggleStyle(.switch)
        .padding(20)
        .frame(width: 440)
        .background(Color.weavePaper)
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
            TextField("", text: text)
                .textFieldStyle(.plain)
                .padding(.horizontal, 11)
                .frame(height: 32)
                .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 10))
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
        VStack(alignment: .leading, spacing: 12) {
            Text(L("这份 OpenVPN 配置需要用户名和密码")).font(.system(size: 15, weight: .semibold))
            TextField(L("用户名"), text: $user)
            SecureField(L("密码"), text: $password)
            HStack {
                Spacer()
                Button(L("取消")) {
                    model.accountRequest = nil
                    dismiss()
                }
                Button(L("导入")) {
                    model.submitAccount(user: user, password: password)
                    dismiss()
                }
                .buttonStyle(.weavePrimary)
                .keyboardShortcut(.defaultAction)
                .disabled(user.isEmpty)
            }
        }
        .textFieldStyle(.roundedBorder)
        .padding(20)
        .frame(width: 360)
        .background(Color.weavePaper)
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
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        var all = model.nodes(of: subscription.id)
        if !trimmed.isEmpty { all = all.filter { label($0).localizedCaseInsensitiveContains(trimmed) } }
        if byDelay, model.testedSubscriptionID == subscription.id {
            all = all.enumerated().sorted { first, second in
                let a = rank(first.element), b = rank(second.element)
                return a == b ? first.offset < second.offset : a < b
            }.map(\.element)
        }
        return all
    }

    private var current: MacSubscription { model.subscriptions.first { $0.id == subscription.id } ?? subscription }

    private func label(_ name: String) -> String { current.settings.aliases[name] ?? ClashNodeNames.display(name) }

    private func rank(_ name: String) -> UInt32 {
        guard let delay = model.nodeDelays[name], delay > 0 else { return .max }
        return delay
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(subscription.name).font(.system(size: 18, weight: .semibold)).foregroundStyle(Color.weaveInk)
                    Text(L("%@ 个节点", model.nodeCount(of: subscription)))
                        .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                }
                Spacer()
                if model.testingNodes, model.testedSubscriptionID == subscription.id {
                    ProgressView().controlSize(.small)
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
                WeaveIconButton(symbol: "xmark", label: "关闭") { dismiss() }
            }
            if !model.canTest(subscription.id) {
                Text(L("连接并使用这个订阅后可以测速")).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
            }
            TextField(L("搜索节点"), text: $query)
                .textFieldStyle(.plain)
                .padding(.horizontal, 11)
                .frame(height: 34)
                .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 10))
            ScrollView {
                LazyVStack(spacing: 3) {
                    node(nil)
                    let matches = names
                    if matches.isEmpty, !query.isEmpty { Text(L("没有匹配的节点")).foregroundStyle(Color.weaveMuted) }
                    ForEach(matches, id: \.self) { node($0) }
                }
            }
        }
        .padding(20)
        .frame(width: 480, height: 560)
        .background(Color.weavePaper)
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
        return Button {
            model.selectSubscription(subscription.id)
            model.selectNode(name)
        } label: {
            HStack(spacing: 10) {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(selected ? Color.weaveInk : Color.weaveStroke)
                Text(name.map(label) ?? L("自动选择"))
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
            .frame(minHeight: 32)
            .background(selected ? Color.weavePrimaryContainer : .clear, in: RoundedRectangle(cornerRadius: 9))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu {
            if let name {
                Button(L("重命名")) {
                    alias = label(name)
                    renaming = name
                }
                Button(L("隐藏这个节点")) { change { $0.hidden.insert(name) } }
                Button(L("分享")) { sharing = SharedNode(name: label(name), link: link(name)) }
            }
        }
    }

    /// Nil when a link would lose or add a setting.
    private func link(_ name: String) -> String? {
        guard var node = try? OverrideDocument.node(named: name, in: current.payload) else { return nil }
        // The link carries the name the user sees.
        node["name"] = .string(label(name))
        return NodeShareLink.export(node)
    }

    private func change(_ edit: (inout SubscriptionOptions) -> Void) {
        try? model.vault.modify(subscription.id) { value in
            var options = value.settings
            edit(&options)
            value.options = options == SubscriptionOptions() ? nil : options
        }
    }
}
