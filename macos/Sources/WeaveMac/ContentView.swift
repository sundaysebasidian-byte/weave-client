import AppKit
import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var vault: SubscriptionVault
    @ObservedObject private var presence = WindowPresence.shared
    @State private var destination: MacDestination = .connection

    var body: some View {
        let preferences = model.preferences
        ZStack {
            // Removed while locked, which also closes any sheet showing subscription contents.
            if preferences.locked {
                LockView()
            } else if !vault.isLoaded {
                OpeningView()
            } else if presence.closed {
                Color.weaveCanvas
            } else {
                // Rebuilt when the palette or language changes so every colour and label is read again.
                MainView(destination: $destination)
                    .id("\(preferences.palette.rawValue).\(preferences.language.rawValue)")
            }
        }
        .environment(\.layoutDirection, preferences.language == .ar ? .rightToLeft : .leftToRight)
        .environment(\.locale, Locale(identifier: preferences.language.rawValue))
        .background(WeaveWindowChrome())
        // Otherwise SwiftUI draws the toolbar's own material over the rail and the paintings.
        .toolbarBackground(.hidden, for: .windowToolbar)
        .modifier(NoWindowTitle())
        .tint(.weaveTeal)
        .frame(minWidth: 900, minHeight: 620)
    }
}

/// The rail already carries the name.
private struct NoWindowTitle: ViewModifier {
    func body(content: Content) -> some View {
        if #available(macOS 15, *) { content.toolbar(removing: .title) } else { content }
    }
}

/// Shown while the keychain is read, which can wait on a password prompt from macOS.
private struct OpeningView: View {
    var body: some View {
        VStack(spacing: 16) {
            WeaveIconView(icon: .mark, size: 54)
            Text(L("正在打开订阅库")).font(.system(size: 18, weight: .semibold))
            Text(L("钥匙串用于解锁本机订阅。请先确认请求来自 Weave，再决定是否允许。"))
                .font(.system(size: 13))
                .foregroundStyle(Color.weaveMuted)
                .multilineTextAlignment(.center)
        }
        .padding(32)
        .foregroundStyle(Color.weaveInk)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.weaveCanvas.ignoresSafeArea())
    }
}

private struct LockView: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        VStack(spacing: 16) {
            WeaveIconView(icon: .mark, size: 54)
            Text(L("Weave 已上锁")).font(.system(size: 18, weight: .semibold))
            Button(L("解锁")) { Task { await model.preferences.unlock() } }
                .buttonStyle(.weavePrimary)
                .keyboardShortcut(.defaultAction)
        }
        .foregroundStyle(Color.weaveInk)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.weaveCanvas.ignoresSafeArea())
        // Hiding the app locks it; a password prompt must not pop up from a hidden window.
        .task { if NSApplication.shared.isActive { await model.preferences.unlock() } }
    }
}

private struct MainView: View {
    @EnvironmentObject private var vault: SubscriptionVault
    @EnvironmentObject private var model: AppModel
    @Binding var destination: MacDestination
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var showImporter = false
    @State private var showGuide = false
    /// Pages are built when first opened and then keep their place.
    @State private var opened: Set<MacDestination> = []

    var body: some View {
        WeaveShell(destination: $destination) {
            ZStack {
                retainedPage(ConnectionView(exit: model.core.live.exit, manager: model.core.serviceManager, active: destination == .connection, addSubscription: add,
                                            open: navigate), for: .connection)
                retainedPage(RoutesView(active: destination == .routes), for: .routes)
                retainedPage(SubscriptionsView(addSubscription: add), for: .subscriptions)
                retainedPage(TransferView(), for: .transfer)
                retainedPage(DiagnosticsView(active: destination == .diagnostics), for: .diagnostics)
                retainedPage(SettingsView(active: destination == .settings), for: .settings)
            }
        }
        .onChange(of: destination, initial: true) { _, page in
            if keepsDrafts(page) { opened.insert(page) }
        }
        .safeAreaInset(edge: .top, spacing: 0) { notices }
        .sheet(isPresented: $showGuide) {
            PermissionGuide().environmentObject(model)
        }
        .onAppear {
            guard !model.preferences.permissionGuideShown else { return }
            model.preferences.permissionGuideShown = true
            showGuide = true
        }
        .sheet(item: $model.pendingSubscriptionUpdate) { pending in
            SubscriptionUpdatePreview(pending: pending).environmentObject(model)
        }
        .sheet(isPresented: $showImporter) {
            DirectSubscriptionImportSheet().environmentObject(model)
        }
        .sheet(item: Binding(get: { showImporter ? nil : model.accountRequest }, set: { model.accountRequest = $0 })) { _ in
            ProfileAccountSheet().environmentObject(model)
        }

    }

    private func navigate(_ page: MacDestination) {
        withAnimation(reduceMotion ? nil : .easeOut(duration: 0.15)) { destination = page }
    }

    private func add() {
        model.resetDirectImportMessage()
        showImporter = true
    }

    @ViewBuilder private var notices: some View {
        if let error = vault.lastError {
            Label(L(error), systemImage: "exclamationmark.lock.fill")
                .font(.callout)
                .foregroundStyle(.red)
                .padding()
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color.weaveCanvas)
        }
        if let notice = model.selectionIssue ?? model.selectionNotice {
            Label(L(notice), systemImage: "exclamationmark.triangle")
                .font(.callout)
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color.weaveCanvas)
        }
        if let issue = model.updater.installationIssue {
            HStack(spacing: 12) {
                Text(issue).font(.callout).fixedSize(horizontal: false, vertical: true)
                Spacer()
                Button(L("检查更新")) { Task { await model.updater.check() } }
                WeaveIconButton(symbol: "xmark", label: "关闭") { model.updater.dismissInstallationIssue() }
            }
            .foregroundStyle(Color.weaveInk)
            .padding(.vertical, 8)
            .padding(.horizontal, 16)
            .weaveRaised(radius: 18)
            .padding(.top, 8)
        }
        if case let .ready(version) = model.updater.state {
            HStack(spacing: 12) {
                Text(L("%@ 已下载，重启后生效", version)).font(.callout)
                Button(L("重启并安装")) { model.updater.installAndRestart() }.buttonStyle(.weavePrimary)
            }
            .foregroundStyle(Color.weaveInk)
            .padding(.vertical, 8)
            .padding(.horizontal, 16)
            .weaveRaised(radius: 24)
            .padding(.top, 8)
            .frame(maxWidth: .infinity)
        }
        if model.tunEnabled { ServiceBlockedNotice(manager: model.core.serviceManager) }
        if model.core.blocking, model.core.state == .stopped || model.core.state == .failed {
            HStack(spacing: 12) {
                Text(L("断网保护生效中：除本地网络外已暂停联网")).font(.callout)
                Button(L("解除")) { model.releaseBlock() }.buttonStyle(.weavePrimary)
            }
            .foregroundStyle(Color.weaveInk)
            .padding(.vertical, 8)
            .padding(.horizontal, 16)
            .weaveRaised(radius: 24)
            .padding(.top, 8)
            .frame(maxWidth: .infinity)
        }
        if model.reconnectNeeded, model.core.state.isConnected {
            HStack(spacing: 12) {
                Text(L("设置已改动，重新连接后生效")).font(.callout)
                Button(L("重新连接")) { model.reconnect() }.buttonStyle(.weavePrimary)
                    .disabled(model.nodeCacheLoading || model.selectionIssue != nil)
            }
            .foregroundStyle(Color.weaveInk)
            .padding(.vertical, 8)
            .padding(.horizontal, 16)
            .weaveRaised(radius: 24)
            .padding(.top, 8)
            .frame(maxWidth: .infinity)
        }
    }

    // A route editor, pending diagnosis, or a nonmodal settings draft must
    // survive ordinary page navigation; purely display pages have no such draft.
    private func keepsDrafts(_ page: MacDestination) -> Bool {
        switch page {
        case .routes, .settings, .diagnostics, .subscriptions: true
        case .connection, .transfer: false
        }
    }

    @ViewBuilder private func retainedPage<Content: View>(
        _ content: @autoclosure () -> Content,
        for item: MacDestination
    ) -> some View {
        if destination == item || opened.contains(item) {
            content()
                // The painted themes draw their picture once behind every page.
                .background(WeavePalette.current.art == nil ? Color.weaveCanvas : .clear)
                .environment(\.weavePage, item)
                .opacity(destination == item ? 1 : 0)
                .allowsHitTesting(destination == item)
                .disabled(destination != item)
                .accessibilityHidden(destination != item)
                .zIndex(destination == item ? 1 : 0)
                .animation(reduceMotion ? nil : .easeOut(duration: 0.15), value: destination)
                .transition(reduceMotion ? .identity : .opacity)
        }
    }
}

private struct ConnectionView: View {
    @EnvironmentObject private var model: AppModel
    @ObservedObject var exit: LiveMeter.ExitStatus
    @ObservedObject var manager: CoreServiceManager
    @ObservedObject private var presence = WindowPresence.shared
    let active: Bool
    let addSubscription: @MainActor () -> Void
    let open: @MainActor (MacDestination) -> Void

    var body: some View {
        let core = model.core
        let live = core.live
        let presentation = model.connectionPresentation(latency: exit.latency)
        HomeScreen(display: HomeDisplay(
            state: presentation.state, message: model.preparingConnection ? "正在连接" : core.message, since: core.connectedSince,
            reading: active && presence.visible ? LiveReading(latency: exit.latency) : live.reading,
            subscriptions: model.subscriptions, selectedSubscriptionID: model.selectedSubscriptionID,
            nodes: model.selectedNodes, selectedNode: model.selectedNodeName, useTun: model.tunEnabled,
            canStop: presentation.canStop, canToggle: presentation.canToggle, disabledReason: presentation.disabledReason, coreAvailable: core.coreAvailable,
            needsService: model.tunEnabled && (manager.status != .enabled || manager.blockedBySystem),
            updatingService: manager.status == .outdated,
            canInstallService: manager.identityValid && !manager.blockedBySystem && !manager.busy && !core.hasOwnedSession,
            mode: model.routing.mode, groups: model.routing.groups, mainGroup: model.routing.mainGroup
        ), actions: HomeActions(
            toggle: model.toggleConnection, selectSubscription: { model.selectSubscription($0) },
            selectNode: { model.selectNode($0) }, selectGroup: { model.setMainGroup($0) }, setTun: { model.setTunEnabled($0) },
            setMode: { mode in model.updateRouting { $0.mode = mode } }, measure: { model.core.measureLatency() },
            installService: { Task { await model.installTunAndRetry() } },
            addSubscription: addSubscription, open: open
        ), active: active && presence.visible, live: active && presence.visible ? live : nil)
        .onChange(of: active && presence.visible, initial: true) { _, watching in live.watch(.home, watching) }
        .onDisappear { live.watch(.home, false) }
    }
}

private struct SubscriptionUpdatePreview: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let pending: PendingSubscriptionUpdate

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(L("检查订阅更新")).font(.title2.bold())
            Text(pending.original.name).font(.headline)
            Text(L("%@ → %@ 个节点 · 新增 %@ · 移除 %@", pending.original.nodeCount, pending.nodes.count, pending.added.count, pending.removed.count))
            if let fixed = model.selectedNodeName, model.selectedSubscriptionID == pending.id, !pending.nodes.contains(fixed) {
                Label(L("固定节点“%@”将不可用，保存后需要重新选择出口。", ClashNodeNames.display(fixed)), systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.orange)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(pending.added, id: \.self) { Text("＋ \(ClashNodeNames.display($0))") }
                    ForEach(pending.removed, id: \.self) { Text("－ \(ClashNodeNames.display($0))") }
                    if pending.added.isEmpty && pending.removed.isEmpty { Text(L("节点名称未变，连接参数可能更新。")) }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }.frame(maxHeight: 220)
            Text(L("保存后新连接会使用新内容；当前连接保持不变。")).font(.callout).foregroundStyle(.secondary)
            HStack {
                Spacer()
                Button(L("取消")) { dismiss() }.keyboardShortcut(.cancelAction)
                Button(L("保存更新")) { Task { await model.applyPendingSubscriptionUpdate() } }
                    .disabled(model.directImportBusy)
                    .keyboardShortcut(.defaultAction)
            }
        }.padding(24).frame(width: 520)
    }
}

struct SubscriptionEditorSheet: View {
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
                PageHeader(title: "编辑订阅")
                Spacer()
                Button(L("关闭")) { dismiss() }
                    .buttonStyle(.plain)
            }
            TextField(L("订阅名称"), text: $name)
                .textFieldStyle(.roundedBorder)
            TextField(L("HTTPS 来源（可选）"), text: $source)
                .textFieldStyle(.roundedBorder)
                .font(.system(size: 12, design: .monospaced))
            TextEditor(text: $payload)
                .font(.system(size: 12, design: .monospaced))
                .frame(minHeight: 330)
                .padding(8)
                .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 14))
            HStack {
                Text(L("保存前会再次剥离 Clash 控制面字段并校验节点"))
                    .font(.caption)
                    .foregroundStyle(Color.weaveMuted)
                Spacer()
                Button(L("保存")) {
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
                Text(L(message))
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
    @State private var userAgent = ""

    private var trimmedLink: String {
        subscriptionLink.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var importSucceeded: Bool {
        model.directImportSucceeded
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
                    Text(L("添加订阅"))
                        .font(.system(size: 23, weight: .black, design: .rounded))
                        .foregroundStyle(Color.weaveInk)
                    Text(L("导入前会校验格式和 Mihomo 节点"))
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
                WeaveSectionLabel(L("名称（可选）"))
                TextField(L("留空则使用订阅名称"), text: $subscriptionName)
                    .textFieldStyle(.plain)
                    .padding(.horizontal, 14)
                    .frame(height: 44)
                    .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 13))

                WeaveSectionLabel(L("订阅链接"))
                    .padding(.top, 4)
                TextField(L("HTTPS、分享链接、配置内容或 weave://lan/…"), text: $subscriptionLink)
                    .textFieldStyle(.plain)
                    .font(.system(size: 12, design: .monospaced))
                    .padding(.horizontal, 14)
                    .frame(height: 44)
                    .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 13))

                TextField(L("User-Agent（可选，仅链接订阅）"), text: $userAgent)
                    .textFieldStyle(.plain)
                    .font(.system(size: 12))
                    .padding(.horizontal, 14)
                    .frame(height: 34)
                    .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 11))

                Button {
                    model.importSubscriptionURL(
                        name: subscriptionName,
                        rawURL: subscriptionLink,
                        userAgent: userAgent.trimmingCharacters(in: .whitespaces)
                    )
                } label: {
                    HStack {
                        Text(L("从链接导入"))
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
                    title: L("识别二维码图片"),
                    subtitle: L("链接或配置内容")
                ) {
                    model.importSubscriptionQRCode(name: subscriptionName)
                }
                DirectImportOption(
                    icon: "doc.badge.plus",
                    title: L("选择配置文件"),
                    subtitle: "Clash · sing-box · Xray · WireGuard · OpenVPN"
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
                    Text(L(model.directImportMessage))
                        .lineLimit(8)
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
        .sheet(item: $model.accountRequest) { _ in
            ProfileAccountSheet().environmentObject(model)
        }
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
                PageHeader(title: "局域网互传")

                HStack(alignment: .top, spacing: 18) {
                    VStack(alignment: .leading, spacing: 16) {
                        WeaveCardTitle(
                            icon: "qrcode",
                            title: L("从这台 Mac 导出"),
                            subtitle: L("一次性二维码或链接")
                        )
                        Text(L("传输 %@ 个订阅。密钥只存在于二维码和链接中。", model.subscriptions.count))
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
                            Text(L("确认短码：%@", exportLink.confirmationCode))
                                .font(.system(size: 16, weight: .bold, design: .monospaced))
                                .foregroundStyle(Color.weaveTeal)
                            HStack {
                                Button(L("复制链接")) { model.copyTransferLink() }
                                Button(L("立即失效"), role: .destructive) { model.stopExport() }
                            }
                        } else {
                            Button {
                                model.startExport()
                            } label: {
                                HStack {
                                    Text(L("生成传输码"))
                                    Spacer()
                                    Image(systemName: "arrow.up.right")
                                }
                                .weavePrimaryButton()
                            }
                            .buttonStyle(.plain)
                            .disabled(model.subscriptions.isEmpty || model.transferBusy)
                        }
                        if !model.exportMessage.isEmpty {
                            Text(L(model.exportMessage))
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
                            title: L("导入到这台 Mac"),
                            subtitle: L("链接或二维码图片")
                        )
                        TextField("weave://lan/…", text: $model.importLink)
                            .textFieldStyle(.plain)
                            .font(.system(size: 12, design: .monospaced))
                            .padding(.horizontal, 14)
                            .frame(height: 46)
                            .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 14))
                        TextField(L("发送设备显示的 6 位短码"), text: $model.importConfirmationCode)
                            .textFieldStyle(.plain)
                            .font(.system(size: 12, design: .monospaced))
                            .padding(.horizontal, 14)
                            .frame(height: 46)
                            .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 14))
                        Button {
                            model.importFromCurrentLink()
                        } label: {
                            HStack {
                                Text(L("从链接导入"))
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
                                Text(L("识别二维码图片"))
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
                        Text(L(model.transferMessage))
                    }
                    .font(.caption)
                    .foregroundStyle(Color.weaveGood)
                    .padding(15)
                    .background(Color.weaveGood.opacity(0.1), in: RoundedRectangle(cornerRadius: 15))
                }

                Text(L("仅接受私有局域网地址 · 传输一次或 5 分钟后失效 · HTTP 不承载明文"))
                    .font(.caption2)
                    .foregroundStyle(Color.weaveMuted)
            }
            .padding(28)
            .modifier(MonetHeaderTracking())
        }
        .coordinateSpace(name: MonetHeaderTracking.space)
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
