import SwiftUI

struct SubscriptionsView: View {
    @EnvironmentObject private var model: AppModel
    let addSubscription: () -> Void
    @State private var editing: MacSubscription?
    @State private var browsing: MacSubscription?
    @State private var removing: MacSubscription?

    var body: some View {
        WeavePage {
            PageHeader(title: "订阅") {
                Button(action: addSubscription) { Label(L("添加订阅"), systemImage: "plus") }
                    .buttonStyle(.weavePrimary)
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
        .confirmationDialog(L("永久删除订阅"), isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            presenting: removing) { subscription in
            Button(L("删除"), role: .destructive) { model.vault.remove(subscription) }
        } message: { subscription in
            Text("\(subscription.name)\n\(L("指向它的分流规则会被阻止，直到重新选择出口。"))")
        }
    }

    private func row(_ subscription: MacSubscription) -> some View {
        WeaveRow(title: subscription.name,
                 subtitle: "\(L("%@ 个节点", subscription.nodeCount)) · \(subscription.updatedAt.formatted(Date.FormatStyle(date: .abbreviated, time: .shortened, locale: Locale(identifier: Localization.current.rawValue))))",
                 verbatim: true) {
            Image(systemName: model.selectedSubscriptionID == subscription.id ? "checkmark.circle.fill" : "square.stack.3d.up")
        } trailing: {
            WeaveIconButton(symbol: "list.bullet", label: "节点") { browsing = subscription }
            if model.refreshingSubscriptionID == subscription.id {
                ProgressView().controlSize(.small).frame(width: 30, height: 30)
            } else {
                WeaveIconButton(symbol: "arrow.clockwise", label: "刷新 HTTPS 订阅") { model.refreshSubscription(subscription) }
                    .disabled(model.refreshingSubscriptionID != nil)
            }
            WeaveIconButton(symbol: "pencil", label: "编辑订阅") { editing = subscription }
            WeaveIconButton(symbol: "trash", label: "永久删除订阅", destructive: true) { removing = subscription }
        }
        .contentShape(Rectangle())
        .onTapGesture { browsing = subscription }
    }
}

/// The subscription's nodes: search, measure through the running session, and pick the exit.
struct NodeSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let subscription: MacSubscription
    @State private var query = ""
    @State private var byDelay = false

    private var names: [String] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        var all = model.nodes(of: subscription.id)
        if !trimmed.isEmpty { all = all.filter { ClashNodeNames.display($0).localizedCaseInsensitiveContains(trimmed) } }
        if byDelay, model.testedSubscriptionID == subscription.id {
            all = all.enumerated().sorted { first, second in
                let a = rank(first.element), b = rank(second.element)
                return a == b ? first.offset < second.offset : a < b
            }.map(\.element)
        }
        return all
    }

    private func rank(_ name: String) -> UInt32 {
        guard let delay = model.nodeDelays[name], delay > 0 else { return .max }
        return delay
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(subscription.name).font(.system(size: 18, weight: .semibold)).foregroundStyle(Color.weaveInk)
                    Text(L("%@ 个节点", model.nodes(of: subscription.id).count))
                        .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                }
                Spacer()
                if model.testingNodes, model.testedSubscriptionID == subscription.id {
                    ProgressView().controlSize(.small)
                    Button(L("停止")) { model.cancelNodeTest() }
                } else {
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
                    ForEach(names, id: \.self) { node($0) }
                }
            }
        }
        .padding(20)
        .frame(width: 480, height: 560)
        .background(Color.weavePaper)
    }

    private func node(_ name: String?) -> some View {
        let selected = model.selectedSubscriptionID == subscription.id && model.selectedNodeName == name
        return Button {
            model.selectSubscription(subscription.id)
            model.selectNode(name)
        } label: {
            HStack(spacing: 10) {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(selected ? Color.weaveInk : Color.weaveStroke)
                Text(name.map(ClashNodeNames.display) ?? L("自动选择"))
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
    }
}
