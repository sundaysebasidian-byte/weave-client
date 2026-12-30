import AppKit
import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var vault: SubscriptionVault
    @EnvironmentObject private var model: AppModel
    @State private var destination: MacDestination = .connection
    @State private var showImporter = false

    var body: some View {
        WeaveShell(destination: $destination) {
            ZStack {
                retainedPage(ConnectionView(active: destination == .connection, addSubscription: {
                    model.resetDirectImportMessage()
                    showImporter = true
                }, open: { destination = $0 }), for: .connection)
                retainedPage(SubscriptionListView(), for: .subscriptions)
                retainedPage(TransferView(), for: .transfer)
                retainedPage(SettingsView(), for: .settings)
            }
        }
        .background(WeaveWindowChrome())
        .tint(.weaveTeal)
        .safeAreaInset(edge: .top, spacing: 0) {
            if let error = vault.lastError {
                Label(error, systemImage: "exclamationmark.lock.fill")
                    .font(.callout)
                    .foregroundStyle(.red)
                    .padding()
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color.weaveCanvas)
                    .accessibilityLabel("订阅存储错误：\(error)")
            }
            if let notice = model.selectionIssue ?? model.selectionNotice {
                Label(notice, systemImage: "exclamationmark.triangle")
                    .font(.callout)
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color.weaveCanvas)
            }
        }
        .sheet(item: $model.pendingSubscriptionUpdate) { pending in
            SubscriptionUpdatePreview(pending: pending).environmentObject(model)
        }
        .sheet(isPresented: $showImporter) {
            DirectSubscriptionImportSheet().environmentObject(model)
        }
        .transaction { transaction in
            transaction.animation = nil
            transaction.disablesAnimations = true
        }
        .frame(minWidth: 900, minHeight: 620)
    }

    private func retainedPage<Content: View>(
        _ content: Content,
        for item: MacDestination
    ) -> some View {
        content
            .background(Color.weaveCanvas)
            // A tiny non-zero opacity keeps SwiftUI from deferring the first render
            // of hidden ScrollViews; the active page is opaque and covers them.
            .opacity(destination == item ? 1 : 0.001)
            .allowsHitTesting(destination == item)
            .accessibilityHidden(destination != item)
            .zIndex(destination == item ? 1 : 0)
    }
}

private struct ConnectionView: View {
    @EnvironmentObject private var model: AppModel
    let active: Bool
    let addSubscription: @MainActor () -> Void
    let open: @MainActor (MacDestination) -> Void

    var body: some View {
        let core = model.core
        let canStop = core.hasOwnedSession || core.state == .starting
        let blocked = core.state == .stopping ||
            ((!core.coreAvailable || model.selectedSubscription == nil || model.nodeCacheLoading || model.selectionIssue != nil)
             && !core.state.isActive && !core.hasOwnedSession)
        HomeScreen(display: HomeDisplay(
            state: core.state, message: core.message, since: core.connectedSince, reading: core.reading,
            subscriptions: model.subscriptions, selectedSubscriptionID: model.selectedSubscriptionID,
            nodes: model.selectedNodes, selectedNode: model.selectedNodeName, useTun: model.tunEnabled,
            canStop: canStop, canToggle: !blocked, coreAvailable: core.coreAvailable,
            needsService: model.tunEnabled && core.serviceManager.status != .enabled
        ), actions: HomeActions(
            toggle: model.toggleConnection, selectSubscription: model.selectSubscription,
            selectNode: model.selectNode, setTun: model.setTunEnabled, measure: core.measureLatency,
            addSubscription: addSubscription, open: open
        ), active: active)
    }
}

private struct SubscriptionListView: View {
    @EnvironmentObject private var model: AppModel
    @State private var showImporter = false
    @State private var editingSubscription: MacSubscription?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack(alignment: .bottom, spacing: 18) {
                    WeavePageHeader(eyebrow: "SOURCES", title: "订阅")
                    Spacer()
                    Button {
                        model.resetDirectImportMessage()
                        showImporter = true
                    } label: {
                        HStack(spacing: 8) {
                            Image(systemName: "plus")
                            Text("添加订阅")
                        }
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(Color.weaveInk)
                        .padding(.horizontal, 16)
                        .frame(height: 40)
                        .background(Color.weaveAcid, in: RoundedRectangle(cornerRadius: 13))
                    }
                    .buttonStyle(.plain)
                }

                HStack(spacing: 14) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 15).fill(Color.weaveAcid)
                        Image(systemName: "arrow.triangle.2.circlepath")
                            .font(.system(size: 19, weight: .bold))
                            .foregroundStyle(Color.weaveInk)
                    }
                    .frame(width: 48, height: 48)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("本机订阅已载入")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundStyle(Color.weaveInk)
                        Text("共 \(model.subscriptions.reduce(0) { $0 + $1.nodeCount }) 个节点 · 自动刷新可用")
                            .font(.caption)
                            .foregroundStyle(Color.weaveMuted)
                    }
                    Spacer()
                    Text("KEYCHAIN")
                        .font(.system(size: 9, weight: .bold))
                        .tracking(1.2)
                        .foregroundStyle(Color.weaveMuted)
                }
                .padding(19)
                .weaveCard(radius: 22)

                if model.subscriptions.isEmpty {
                    VStack(spacing: 12) {
                        Image(systemName: "server.rack")
                            .font(.system(size: 30))
                            .foregroundStyle(Color.weaveMuted)
                        Text("还没有订阅")
                            .font(.title3.bold())
                        Text("可从链接、二维码图片或配置文件直接导入")
                            .font(.caption)
                            .foregroundStyle(Color.weaveMuted)
                    }
                    .frame(maxWidth: .infinity, minHeight: 210)
                    .weaveCard()
                } else {
                    LazyVStack(spacing: 12) {
                        ForEach(model.subscriptions) { subscription in
                            HStack(spacing: 15) {
                                ZStack {
                                    RoundedRectangle(cornerRadius: 15)
                                        .fill(Color.weaveAcid.opacity(0.74))
                                    Text(String(subscription.name.prefix(1)).uppercased())
                                        .font(.system(size: 17, weight: .black, design: .rounded))
                                        .foregroundStyle(Color.weaveInk)
                                }
                                .frame(width: 48, height: 48)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(subscription.name)
                                        .font(.system(size: 15, weight: .bold))
                                    Text("\(subscription.nodeCount) 个节点 · 本机加密")
                                        .font(.caption)
                                        .foregroundStyle(Color.weaveMuted)
                                }
                                Spacer()
                                Button {
                                    editingSubscription = subscription
                                } label: {
                                    Image(systemName: "pencil")
                                        .foregroundStyle(Color.weaveTeal)
                                        .frame(width: 34, height: 34)
                                        .background(
                                            Color.weaveTeal.opacity(0.10),
                                            in: RoundedRectangle(cornerRadius: 11)
                                        )
                                }
                                .buttonStyle(.plain)
                                .help("编辑订阅")
                                Button {
                                    model.refreshSubscription(subscription)
                                } label: {
                                    if model.refreshingSubscriptionID == subscription.id {
                                        ProgressView()
                                            .controlSize(.small)
                                    } else {
                                        Image(systemName: "arrow.clockwise")
                                    }
                                }
                                .foregroundStyle(Color.weaveTeal)
                                .frame(width: 34, height: 34)
                                .background(
                                    Color.weaveTeal.opacity(0.10),
                                    in: RoundedRectangle(cornerRadius: 11)
                                )
                                .buttonStyle(.plain)
                                .disabled(model.refreshingSubscriptionID != nil)
                                .help("刷新 HTTPS 订阅")
                                Button(role: .destructive) {
                                    model.vault.remove(subscription)
                                } label: {
                                    Image(systemName: "trash")
                                        .foregroundStyle(Color.weaveError)
                                        .frame(width: 34, height: 34)
                                        .background(
                                            Color.weaveError.opacity(0.08),
                                            in: RoundedRectangle(cornerRadius: 11)
                                        )
                                }
                                .buttonStyle(.plain)
                                .help("永久删除订阅")
                            }
                            .padding(15)
                            .weaveCard()
                        }
                    }
                }

                HStack(spacing: 10) {
                    Image(systemName: "lock.shield.fill")
                        .foregroundStyle(Color.weaveGood)
                    Text("订阅正文使用 Keychain 主密钥和 AES-256-GCM 保存在本机。")
                        .font(.caption)
                        .foregroundStyle(Color.weaveMuted)
                }
                .padding(.top, 2)
            }
            .padding(28)
        }
        .sheet(isPresented: $showImporter) {
            DirectSubscriptionImportSheet()
                .environmentObject(model)
        }
        .sheet(item: $editingSubscription) { subscription in
            SubscriptionEditorSheet(subscription: subscription)
                .environmentObject(model)
        }
    }
}

private struct SubscriptionUpdatePreview: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let pending: PendingSubscriptionUpdate

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("检查订阅更新").font(.title2.bold())
            Text(pending.original.name).font(.headline)
            Text("\(pending.original.nodeCount) → \(pending.nodes.count) 个节点 · 新增 \(pending.added.count) · 移除 \(pending.removed.count)")
            if let fixed = model.selectedNodeName, model.selectedSubscriptionID == pending.id, !pending.nodes.contains(fixed) {
                Label("固定节点“\(ClashNodeNames.display(fixed))”将不可用，保存后需要重新选择出口。", systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.orange)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(pending.added, id: \.self) { Text("＋ \(ClashNodeNames.display($0))") }
                    ForEach(pending.removed, id: \.self) { Text("－ \(ClashNodeNames.display($0))") }
                    if pending.added.isEmpty && pending.removed.isEmpty { Text("节点名称未变，连接参数可能更新。") }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }.frame(maxHeight: 220)
            Text("保存后将在下次连接时生效；当前连接保持不变。").font(.callout).foregroundStyle(.secondary)
            HStack {
                Spacer()
                Button("取消") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("保存更新") { Task { await model.applyPendingSubscriptionUpdate() } }
                    .disabled(model.directImportBusy)
                    .keyboardShortcut(.defaultAction)
            }
        }.padding(24).frame(width: 520)
    }
}

private struct SubscriptionEditorSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var model: AppModel
    let subscription: MacSubscription
    @State private var name: String
    @State private var source: String
    @State private var payload: String
    @State private var message = ""

    init(subscription: MacSubscription) {
        self.subscription = subscription
        _name = State(initialValue: subscription.name)
        _source = State(initialValue: subscription.source)
        _payload = State(initialValue: subscription.payload)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                WeavePageHeader(eyebrow: "EDIT SOURCE", title: "编辑订阅")
                Spacer()
                Button("关闭") { dismiss() }
                    .buttonStyle(.plain)
            }
            TextField("订阅名称", text: $name)
                .textFieldStyle(.roundedBorder)
            TextField("HTTPS 来源（可选）", text: $source)
                .textFieldStyle(.roundedBorder)
                .font(.system(size: 12, design: .monospaced))
            TextEditor(text: $payload)
                .font(.system(size: 12, design: .monospaced))
                .frame(minHeight: 330)
                .padding(8)
                .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 14))
            HStack {
                Text("保存前会再次剥离 Clash 控制面字段并校验节点")
                    .font(.caption)
                    .foregroundStyle(Color.weaveMuted)
                Spacer()
                Button("保存") {
                    Task {
                        let saved = await model.updateSubscription(
                            original: subscription, name: name, source: source, payload: payload)
                        message = model.directImportMessage
                        if saved { dismiss() }
                    }
                }
                .disabled(model.directImportBusy)
                .weavePrimaryButton()
                .frame(width: 120)
            }
            if !message.isEmpty {
                Text(message)
                    .font(.caption)
                    .foregroundStyle(message == "订阅已更新" ? Color.weaveGood : Color.weaveError)
            }
        }
        .padding(24)
        .frame(width: 720, height: 560)
        .background(Color.weavePaper)
    }
}

private struct DirectSubscriptionImportSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var model: AppModel
    @State private var subscriptionName = ""
    @State private var subscriptionLink = ""

    private var trimmedLink: String {
        subscriptionLink.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var importSucceeded: Bool {
        model.directImportMessage.hasPrefix("已")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            HStack(alignment: .top, spacing: 16) {
                ZStack {
                    RoundedRectangle(cornerRadius: 15)
                        .fill(Color.weaveAcid)
                    Image(systemName: "square.and.arrow.down")
                        .font(.system(size: 19, weight: .bold))
                        .foregroundStyle(Color.weaveInk)
                }
                .frame(width: 48, height: 48)
                VStack(alignment: .leading, spacing: 4) {
                    Text("添加订阅")
                        .font(.system(size: 23, weight: .black, design: .rounded))
                        .foregroundStyle(Color.weaveInk)
                    Text("导入前会校验格式和 Mihomo 节点")
                        .font(.caption)
                        .foregroundStyle(Color.weaveMuted)
                }
                Spacer()
                Button {
                    dismiss()
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 12, weight: .bold))
                        .foregroundStyle(Color.weaveMuted)
                        .frame(width: 30, height: 30)
                        .background(Color.weaveCanvas, in: Circle())
                }
                .buttonStyle(.plain)
                .disabled(model.directImportBusy)
            }

            VStack(alignment: .leading, spacing: 12) {
                WeaveSectionLabel("名称（可选）")
                TextField("留空则使用订阅名称", text: $subscriptionName)
                    .textFieldStyle(.plain)
                    .padding(.horizontal, 14)
                    .frame(height: 44)
                    .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 13))

                WeaveSectionLabel("订阅链接")
                    .padding(.top, 4)
                TextField("HTTPS、URI、Clash YAML 或 weave://lan/…", text: $subscriptionLink)
                    .textFieldStyle(.plain)
                    .font(.system(size: 12, design: .monospaced))
                    .padding(.horizontal, 14)
                    .frame(height: 44)
                    .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 13))

                Button {
                    model.importSubscriptionURL(
                        name: subscriptionName,
                        rawURL: subscriptionLink
                    )
                } label: {
                    HStack {
                        Text("从链接导入")
                        Spacer()
                        Image(systemName: "arrow.down")
                    }
                    .weavePrimaryButton()
                }
                .buttonStyle(.plain)
                .disabled(trimmedLink.isEmpty || model.directImportBusy)
                .opacity(trimmedLink.isEmpty || model.directImportBusy ? 0.46 : 1)
            }
            .padding(17)
            .weaveCard()

            HStack(spacing: 12) {
                DirectImportOption(
                    icon: "qrcode.viewfinder",
                    title: "识别二维码图片",
                    subtitle: "HTTPS、Weave 或 Clash YAML"
                ) {
                    model.importSubscriptionQRCode(name: subscriptionName)
                }
                DirectImportOption(
                    icon: "doc.badge.plus",
                    title: "选择配置文件",
                    subtitle: "Clash / Mihomo YAML"
                ) {
                    model.importSubscriptionFile(name: subscriptionName)
                }
            }
            .disabled(model.directImportBusy)
            .opacity(model.directImportBusy ? 0.56 : 1)

            if model.directImportBusy || !model.directImportMessage.isEmpty {
                HStack(spacing: 10) {
                    if model.directImportBusy {
                        ProgressView()
                            .controlSize(.small)
                    } else {
                        Image(
                            systemName: importSucceeded
                                ? "checkmark.shield.fill"
                                : "exclamationmark.triangle.fill"
                        )
                    }
                    Text(model.directImportMessage)
                        .lineLimit(3)
                }
                .font(.caption)
                .foregroundStyle(importSucceeded ? Color.weaveGood : Color.weaveInk)
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(
                    (importSucceeded ? Color.weaveGood : Color.weaveAcid).opacity(0.12),
                    in: RoundedRectangle(cornerRadius: 14)
                )
            }
        }
        .padding(24)
        .frame(width: 580)
        .background(Color.weavePaper)
    }
}

private struct DirectImportOption: View {
    let icon: String
    let title: String
    let subtitle: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                ZStack {
                    RoundedRectangle(cornerRadius: 12)
                        .fill(Color.weaveAcid.opacity(0.72))
                    Image(systemName: icon)
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(Color.weaveInk)
                }
                .frame(width: 40, height: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 13, weight: .bold))
                    Text(subtitle)
                        .font(.caption2)
                        .foregroundStyle(Color.weaveMuted)
                }
                Spacer(minLength: 6)
                Image(systemName: "chevron.right")
                    .font(.system(size: 10, weight: .bold))
                    .foregroundStyle(Color.weaveMuted)
            }
            .foregroundStyle(Color.weaveInk)
            .padding(14)
            .frame(maxWidth: .infinity)
            .background(Color.weavePaper, in: RoundedRectangle(cornerRadius: 17))
            .overlay {
                RoundedRectangle(cornerRadius: 17)
                    .stroke(Color.weaveStroke, lineWidth: 1)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

private struct TransferView: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                WeavePageHeader(eyebrow: "LOCAL TRANSFER", title: "局域网互传")

                HStack(alignment: .top, spacing: 18) {
                    VStack(alignment: .leading, spacing: 16) {
                        WeaveCardTitle(
                            icon: "qrcode",
                            title: "从这台 Mac 导出",
                            subtitle: "一次性二维码或链接"
                        )
                        Text("传输 \(model.subscriptions.count) 个订阅。密钥只存在于二维码和链接中。")
                            .font(.caption)
                            .foregroundStyle(Color.weaveMuted)

                        if let exportLink = model.exportLink {
                            let url = exportLink.string
                            QRCodeView(value: url)
                                .frame(width: 210, height: 210)
                                .padding(12)
                                .background(.white, in: RoundedRectangle(cornerRadius: 18))
                                .frame(maxWidth: .infinity)
                            Text(url)
                                .font(.caption2.monospaced())
                                .foregroundStyle(Color.weaveMuted)
                                .lineLimit(2)
                                .textSelection(.enabled)
                            Text("确认短码：\(exportLink.confirmationCode)")
                                .font(.system(size: 16, weight: .bold, design: .monospaced))
                                .foregroundStyle(Color.weaveTeal)
                            HStack {
                                Button("复制链接") { model.copyTransferLink() }
                                Button("立即失效", role: .destructive) { model.stopExport() }
                            }
                        } else {
                            Button {
                                model.startExport()
                            } label: {
                                HStack {
                                    Text("生成传输码")
                                    Spacer()
                                    Image(systemName: "arrow.up.right")
                                }
                                .weavePrimaryButton()
                            }
                            .buttonStyle(.plain)
                            .disabled(model.subscriptions.isEmpty || model.transferBusy)
                        }
                        if !model.exportMessage.isEmpty {
                            Text(model.exportMessage)
                                .font(.caption)
                                .foregroundStyle(Color.weaveMuted)
                        }
                    }
                    .padding(20)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .weaveCard()

                    VStack(alignment: .leading, spacing: 16) {
                        WeaveCardTitle(
                            icon: "square.and.arrow.down",
                            title: "导入到这台 Mac",
                            subtitle: "链接或二维码图片"
                        )
                        TextField("weave://lan/…", text: $model.importLink)
                            .textFieldStyle(.plain)
                            .font(.system(size: 12, design: .monospaced))
                            .padding(.horizontal, 14)
                            .frame(height: 46)
                            .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 14))
                        TextField("发送设备显示的 6 位短码", text: $model.importConfirmationCode)
                            .textFieldStyle(.plain)
                            .font(.system(size: 12, design: .monospaced))
                            .padding(.horizontal, 14)
                            .frame(height: 46)
                            .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 14))
                        Button {
                            model.importFromCurrentLink()
                        } label: {
                            HStack {
                                Text("从链接导入")
                                Spacer()
                                Image(systemName: "arrow.down")
                            }
                            .weavePrimaryButton()
                        }
                        .buttonStyle(.plain)
                        .disabled(model.importLink.isEmpty || model.importConfirmationCode.count != 6 || model.transferBusy)

                        Button {
                            model.importQRCodeImage()
                        } label: {
                            HStack {
                                Image(systemName: "photo")
                                Text("识别二维码图片")
                            }
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(Color.weaveInk)
                            .frame(maxWidth: .infinity)
                            .frame(height: 44)
                            .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 14))
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(20)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .weaveCard()
                }

                if !model.transferMessage.isEmpty {
                    HStack(spacing: 10) {
                        Image(systemName: "checkmark.shield.fill")
                        Text(model.transferMessage)
                    }
                    .font(.caption)
                    .foregroundStyle(Color.weaveGood)
                    .padding(15)
                    .background(Color.weaveGood.opacity(0.1), in: RoundedRectangle(cornerRadius: 15))
                }

                Text("仅接受私有局域网地址 · 传输一次或 5 分钟后失效 · HTTP 不承载明文")
                    .font(.caption2)
                    .foregroundStyle(Color.weaveMuted)
            }
            .padding(28)
        }
    }
}

private struct SettingsView: View {
    @EnvironmentObject private var model: AppModel
    private let rows = [
        ("版本", Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "开发构建", "number"),
        ("架构", "Apple Silicon arm64", "cpu"),
        ("本地存储", "Keychain + AES-256-GCM", "lock.fill"),
        ("VPN 模式", "Mihomo 原生双栈 TUN", "network"),
    ]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                WeavePageHeader(eyebrow: "PREFERENCES", title: "设置")
                VStack(spacing: 0) {
                    ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                        HStack(spacing: 13) {
                            Image(systemName: row.2)
                                .foregroundStyle(Color.weaveMuted)
                                .frame(width: 22)
                            Text(row.0)
                                .font(.system(size: 14, weight: .semibold))
                            Spacer()
                            Text(row.1)
                                .font(.system(size: 13))
                                .foregroundStyle(Color.weaveMuted)
                        }
                        .padding(.horizontal, 17)
                        .frame(height: 54)
                        if index < rows.count - 1 {
                            Divider().padding(.leading, 52)
                        }
                    }
                }
                .weaveCard()

                HStack(spacing: 12) {
                    Image(systemName: model.core.state.isConnected ? "network" : "lock.shield")
                        .foregroundStyle(model.core.state.isConnected ? Color.weaveGood : Color.weaveMuted)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("系统代理接管")
                            .font(.system(size: 14, weight: .semibold))
                        Text(model.core.message)
                            .font(.caption)
                            .foregroundStyle(Color.weaveMuted)
                    }
                    Spacer()
                    Text("自动")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(Color.weaveTeal)
                }
                .padding(17)
                .weaveCard()

                VStack(alignment: .leading, spacing: 10) {
                    Toggle(isOn: Binding(
                        get: { model.tunEnabled },
                        set: { model.setTunEnabled($0) },
                    )) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("强制全设备双栈 TUN")
                                .font(.system(size: 14, weight: .semibold))
                            Text("要求 TUN 及双栈路由就绪；需要系统权限")
                                .font(.caption)
                                .foregroundStyle(Color.weaveMuted)
                        }
                    }
                    .toggleStyle(.switch)
                    .disabled(model.core.state.isActive)

                    CoreServiceSettingsView(core: model.core, manager: model.core.serviceManager)

                    Text("TUN 失败时不会自动切换模式。关闭后使用本地 HTTP/HTTPS/SOCKS 系统代理，仅覆盖遵循系统代理的应用。未连接时其他应用仍可能使用原网络。")
                        .font(.caption2)
                        .foregroundStyle(Color.weaveMuted)
                }
                .padding(17)
                .weaveCard()
            }
            .padding(28)
        }
    }
}

private struct WeavePageHeader: View {
    let eyebrow: String
    let title: String

    init(eyebrow: String, title: String) {
        self.eyebrow = eyebrow
        self.title = title
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(eyebrow)
                .font(.system(size: 9, weight: .bold))
                .tracking(1.6)
                .foregroundStyle(Color.weaveMuted)
            Text(title)
                .font(.system(size: 30, weight: .black, design: .rounded))
                .foregroundStyle(Color.weaveInk)
        }
    }
}

private struct WeaveSectionLabel: View {
    let value: String

    init(_ value: String) {
        self.value = value
    }

    var body: some View {
        Text(value)
            .font(.system(size: 11, weight: .bold))
            .tracking(0.8)
            .foregroundStyle(Color.weaveMuted)
    }
}

private struct WeaveCardTitle: View {
    let icon: String
    let title: String
    let subtitle: String

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 13).fill(Color.weaveAcid)
                Image(systemName: icon)
                    .foregroundStyle(Color.weaveInk)
                    .font(.system(size: 16, weight: .bold))
            }
            .frame(width: 42, height: 42)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.system(size: 15, weight: .bold))
                Text(subtitle).font(.caption2).foregroundStyle(Color.weaveMuted)
            }
        }
    }
}

private struct WeaveCardModifier: ViewModifier {
    let radius: CGFloat

    func body(content: Content) -> some View {
        content
            .background(Color.weavePaper, in: RoundedRectangle(cornerRadius: radius))
            .overlay {
                RoundedRectangle(cornerRadius: radius)
                    .stroke(Color.weaveStroke, lineWidth: 1)
            }
    }
}

private extension View {
    func weaveCard() -> some View {
        modifier(WeaveCardModifier(radius: 20))
    }

    func weaveCard(radius: CGFloat) -> some View {
        modifier(WeaveCardModifier(radius: radius))
    }

    func weavePrimaryButton() -> some View {
        font(.system(size: 14, weight: .bold))
            .foregroundStyle(Color.weaveOnPrimary)
            .padding(.horizontal, 17)
            .frame(maxWidth: .infinity)
            .frame(height: 46)
            .background(Color.weavePrimary, in: RoundedRectangle(cornerRadius: 14))
    }
}

private struct CoreServiceSettingsView: View {
    @ObservedObject var core: MihomoController
    @ObservedObject var manager: CoreServiceManager

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(manager.message).font(.caption).foregroundStyle(Color.weaveMuted)
            if manager.status != .notInstalled {
                Text("卸载服务会影响本机所有已登录用户的 TUN 连接。")
                    .font(.caption2).foregroundStyle(Color.weaveMuted)
            }
            HStack {
                if manager.status != .enabled {
                    Button(manager.status == .outdated ? "更新 TUN 服务" : "安装 TUN 服务") { Task { await manager.enable() } }
                        .disabled(!manager.identityValid || manager.busy || core.state.isActive)
                }
                if manager.status != .notInstalled {
                    Button("卸载 TUN 服务") { Task { await core.disableService() } }
                        .disabled(manager.busy || core.state == .starting || core.state == .stopping)
                }
                Button("刷新状态") { manager.refresh() }.disabled(manager.busy)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            manager.refresh()
        }
    }
}
