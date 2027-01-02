import AppKit
import SwiftUI
import UniformTypeIdentifiers
import WeaveCoreRuntime
import WeaveImport

// MARK: Offline policy modules

struct PolicyPackSection: View {
    @EnvironmentObject private var model: AppModel
    @State private var reviewing: ReviewItem?
    @State private var removing: PolicyPack?
    @State private var problem = ""

    private struct ReviewItem: Identifiable {
        let id = UUID()
        let review: PolicyPack.Review
    }

    var body: some View {
        WeaveRow("shippingbox", "离线策略包", subtitle: "导入 .weave-policy JSON") {
            WeaveIconButton(symbol: "plus", label: "导入 .weave-policy JSON", action: choose)
        }
        .sheet(item: $reviewing) { item in PolicyReviewSheet(review: item.review).environmentObject(model) }
        .confirmationDialog(L("删除策略包"), isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            presenting: removing) { pack in
            Button(L("删除"), role: .destructive) { save(model.policyPacks.filter { $0.id != pack.id }) }
        } message: { pack in
            Text(pack.name)
        }
        ForEach(model.policyPacks.sorted { $0.id < $1.id }) { pack in
            WeaveRow(title: pack.name, subtitle: summary(pack), verbatim: true, nested: true) {
                Image(systemName: pack.signature == nil ? "doc.text" : "checkmark.seal")
            } trailing: {
                Toggle(pack.name, isOn: Binding(get: { pack.active }, set: { set(pack.id, active: $0) }))
                    .toggleStyle(.switch)
                    .controlSize(.mini)
                    .labelsHidden()
                WeaveIconButton(symbol: "trash", label: "删除", destructive: true) { removing = pack }
            }
        }
        if !problem.isEmpty {
            Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError)
        }
    }

    private func summary(_ pack: PolicyPack) -> String {
        [L(pack.signature == nil ? "无签名·需复核" : "签名已验证"), "v\(pack.version)", L("%@ 条", pack.rules.count),
         String(pack.sha256.prefix(16))].joined(separator: " · ")
    }

    private func set(_ id: String, active: Bool) {
        var next = model.policyPacks
        guard let index = next.firstIndex(where: { $0.id == id }) else { return }
        next[index].active = active
        save(next)
    }

    private func save(_ packs: [PolicyPack]) {
        do {
            try model.savePolicies(packs)
            problem = ""
        } catch { problem = describe(error) }
    }

    private func choose() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.json, .data]
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        guard panel.runModal() == .OK, let url = panel.url else { return }
        do {
            let values = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
            guard values.isRegularFile == true, let size = values.fileSize, size <= PolicyPack.maxBytes,
                  let text = String(data: try Data(contentsOf: url), encoding: .utf8) else {
                throw ImportFailure("策略包必须为 1–512 KiB")
            }
            reviewing = ReviewItem(review: try model.reviewPolicy(text))
            problem = ""
        } catch { problem = describe(error) }
    }
}

/// What a module would add or change, shown before it is stored.
private struct PolicyReviewSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let review: PolicyPack.Review
    @State private var problem = ""

    var body: some View {
        SheetFrame(title: "检查策略包", width: 520) {
            VStack(alignment: .leading, spacing: 4) {
                Text(review.next.name).font(.system(size: 15, weight: .semibold))
                Text(versions).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                if !review.next.description.isEmpty {
                    Text(review.next.description).font(.system(size: 12)).foregroundStyle(Color.weaveMuted).lineLimit(4)
                }
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(L(review.next.signature == nil ? "无签名·需复核" : "签名已验证")).font(.system(size: 13, weight: .medium))
                if let fingerprint = review.next.fingerprint {
                    Text(L("发布者指纹 %@", fingerprint))
                        .font(.system(size: 11, design: .monospaced))
                        .foregroundStyle(Color.weaveMuted)
                        .textSelection(.enabled)
                } else {
                    Text(L("无法确认是谁写的，请只导入可信来源的文件"))
                        .font(.system(size: 12)).foregroundStyle(Color.weaveError)
                }
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 3) {
                    ForEach(review.capabilities, id: \.self) { item in
                        line("\(item.type.rawValue) → \(title(item.action))", review.previous == nil
                             ? "\(item.after)" : "\(item.before) → \(item.after)")
                    }
                    rules("新增规则", review.added)
                    rules("移除规则", review.removed)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(height: 240)
            Text(L("安装后默认停用，打开开关才生效")).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
            if !problem.isEmpty { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            HStack {
                Spacer()
                Button(L("安装")) {
                    do {
                        try model.installPolicy(review)
                        dismiss()
                    } catch { problem = describe(error) }
                }
                .buttonStyle(.weavePrimary)
                .keyboardShortcut(.defaultAction)
            }
        }
        .foregroundStyle(Color.weaveInk)
    }

    private var versions: String {
        let next = "v\(review.next.version)"
        return "\(review.next.id) · " + (review.previous.map { "v\($0.version) → \(next)" } ?? next)
    }

    private func title(_ action: PolicyPack.Action) -> String {
        switch action {
        case .default: L("默认出口")
        case .direct: L("直连")
        case .reject: L("阻止")
        }
    }

    private func line(_ name: String, _ value: String) -> some View {
        HStack {
            Text(name).font(.system(size: 12, design: .monospaced)).lineLimit(1)
            Spacer()
            Text(value).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
        }
    }

    @ViewBuilder private func rules(_ heading: String, _ list: [PolicyPack.Rule]) -> some View {
        if !list.isEmpty {
            Text(L(heading) + " · \(list.count)").font(.system(size: 12, weight: .semibold)).padding(.top, 8)
            ForEach(Array(list.prefix(100).enumerated()), id: \.offset) { _, rule in
                line(rule.value, title(rule.action))
            }
            if list.count > 100 { Text("…").font(.system(size: 12)) }
        }
    }
}

// MARK: Configuration override

struct ConfigOverrideSection: View {
    @EnvironmentObject private var model: AppModel
    @State private var editing = false

    var body: some View {
        WeaveRow("curlybraces", "配置覆写", subtitle: summary) {
            Button(L("编辑")) { editing = true }
        }
        .sheet(isPresented: $editing) { ConfigOverrideSheet(value: model.configOverride).environmentObject(model) }
    }

    private var summary: String {
        guard model.configOverride.active != nil else { return "用自己的 YAML 补充节点、策略组、规则和 DNS" }
        return "已启用"
    }
}

/// Checks the text while it is typed and says what will and will not apply.
private struct ConfigOverrideSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State var value: OverrideSettings
    @State private var parsed: ConfigOverride?
    @State private var problem = ""

    var body: some View {
        SheetFrame(title: "配置覆写", width: 600) {
            SheetChoice(title: "启用") { Toggle(L("启用"), isOn: $value.enabled).labelsHidden() }
            TextEditor(text: $value.text)
                .font(.system(size: 12, design: .monospaced))
                .scrollContentBackground(.hidden)
                .autocorrectionDisabled()
                .padding(8)
                .frame(height: 320)
                .background(Color.weaveHover, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            if !problem.isEmpty {
                Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError)
            } else if let parsed {
                if !parsed.summary.isEmpty {
                    Text(L("将应用：%@", parsed.summary.map { "\($0.0) \($0.1)" }.joined(separator: " · ")))
                        .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                }
                if !parsed.ignored.isEmpty {
                    Text(L("不会应用：%@", parsed.ignored.prefix(12).joined(separator: ", ")))
                        .font(.system(size: 12)).foregroundStyle(Color.weaveError)
                }
            }
            HStack {
                Spacer()
                Button(L("保存"), action: save)
                    .buttonStyle(.weavePrimary)
                    .disabled(value.enabled && !problem.isEmpty)
            }
        }
        .task(id: value.text) {
            // Waits for a pause in typing; a large document takes a moment to read.
            do { try await Task.sleep(for: .milliseconds(300)) } catch { return }
            check()
        }
    }

    private func check() {
        do {
            let result = try OverrideDocument.read(value.text)
            parsed = result
            problem = ""
            if let name = result.outerGroups.first(where: { name in !model.routing.groups.contains { $0.name == name } }) {
                problem = L("配置覆写引用的策略组不存在：%@", name)
            } else if let name = result.usedSubscriptions.first(where: { name in !model.subscriptions.contains { $0.name == name } }) {
                problem = L("配置覆写引用的订阅不存在：%@", name)
            }
        } catch let error as ConfigOverride.Problem {
            parsed = nil
            problem = L("此处无效：%@", error.path)
        } catch {
            parsed = nil
            problem = describe(error)
        }
    }

    private func save() {
        check()
        guard !value.enabled || problem.isEmpty else { return }
        do {
            try model.saveOverride(value)
            dismiss()
        } catch { problem = describe(error) }
    }
}

// MARK: Sharing one node

struct SharedNode: Identifiable, Sendable {
    let id = UUID()
    /// The link carries the name the user sees.
    let name: String
    let node: String
    let content: PackedText

    /// Nil when a link would lose or add a setting. Reads the whole subscription, so off the main thread.
    func link() -> String? {
        guard var fields = try? OverrideDocument.node(named: node, in: content.text) else { return nil }
        fields["name"] = .string(name)
        return NodeShareLink.export(fields)
    }
}

/// The link holds the node's password, so it is shown only after a warning.
struct NodeShareSheet: View {
    @Environment(\.dismiss) private var dismiss
    let node: SharedNode
    @State private var revealed = false
    @State private var link: String?
    @State private var read = false

    var body: some View {
        SheetFrame(title: "分享", width: 420) {
            Text(node.name).font(.system(size: 14, weight: .medium)).foregroundStyle(Color.weaveInk).lineLimit(1)
            if !read {
                ProgressView().controlSize(.small).frame(maxWidth: .infinity, minHeight: 60)
            } else if let link {
                if revealed {
                    QRCodeView(value: link, label: "节点二维码")
                        .frame(width: 220, height: 220)
                        .frame(maxWidth: .infinity)
                    Text(link)
                        .font(.system(size: 11, design: .monospaced))
                        .foregroundStyle(Color.weaveMuted)
                        .lineLimit(3)
                        .textSelection(.enabled)
                    CopyButton(title: "复制链接") {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(link, forType: .string)
                    }
                } else {
                    Text(L("链接和二维码里有这个节点的密码，拿到的人都能使用它"))
                        .font(.system(size: 13)).foregroundStyle(Color.weaveError)
                    Button(L("显示")) { revealed = true }.buttonStyle(.weavePrimary)
                }
            } else {
                Text(L("这个节点有链接无法表达的设置，分享出去会走样，所以不提供链接"))
                    .font(.system(size: 13)).foregroundStyle(Color.weaveMuted)
            }
        }
        .task {
            let node = node
            link = await Task.detached(priority: .userInitiated) { node.link() }.value
            read = true
        }
    }
}
