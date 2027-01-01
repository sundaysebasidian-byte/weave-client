import AppKit
import SwiftUI
import WeaveCoreBroker
import WeaveCoreRuntime

struct SettingsView: View {
    @EnvironmentObject private var model: AppModel
    var active = true
    @State private var compactRejected = false

    var body: some View {
        WeavePage(lazyContent: true) {
            PageHeader(title: "设置")
            general
            appearance
            connection
            WeaveGroup(title: "系统权限") {
                PermissionRows(core: model.core, manager: model.core.serviceManager)
            }
            network
            BackupSection()
            UpdateSettings(updater: model.updater)
            about
        }
        .onDisappear { MonetArt.releasePreviews() }
    }

    private var preferences: AppPreferences { model.preferences }

    private var appearance: some View {
        WeaveGroup(title: "外观与语言") {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 128), spacing: 12)], spacing: 14) {
                ForEach(WeavePalette.allCases) { palette in
                    swatch(palette)
                }
            }
            .padding(.vertical, 10)
            WeaveRow("character.bubble", "语言") {
                Picker("", selection: Binding(get: { preferences.language }, set: { preferences.language = $0 })) {
                    ForEach(WeaveLanguage.allCases) { Text($0.nativeName).tag($0) }
                }
                .labelsHidden()
                .fixedSize()
            }
        }
    }

    private func swatch(_ palette: WeavePalette) -> some View {
        let shape = RoundedRectangle(cornerRadius: 14, style: .continuous)
        let selected = preferences.palette == palette
        return Button {
            guard preferences.palette != palette else { return }
            palette.art?.seedVisiblePreview()
            preferences.palette = palette
        } label: {
            VStack(spacing: 6) {
                Group {
                    if active { PaletteArtwork(palette: palette) }
                    else { Color.clear }
                }
                .frame(height: 64)
                .clipShape(shape)
                .overlay(shape.strokeBorder(selected ? Color.weaveInk : Color.weaveStroke, lineWidth: selected ? 2 : 0.5))
                Text(L(palette.title))
                    .font(.system(size: 12, weight: selected ? .semibold : .regular))
                    .foregroundStyle(selected ? Color.weaveInk : Color.weaveMuted)
                    .multilineTextAlignment(.center)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("weave.palette."+palette.rawValue)
    }

    private var general: some View {
        WeaveGroup(title: "通用") {
            WeaveRow("bolt.horizontal.circle", "精简模式", subtitle: "释放主界面，保持连接；请先保存正在编辑的内容") {
                Button(L("进入精简模式")) { compactRejected = model.requestCompactMode?(true) != true }
                    .accessibilityIdentifier("weave.presentation.compact")
                    .disabled(!model.vault.isLoaded || model.vault.isReadOnly || model.requestCompactMode == nil)
            }
            if compactRejected {
                Text(L("请结束编辑或退出全屏，再进入精简模式。"))
                    .font(.system(size: 12))
                    .foregroundStyle(Color.weaveMuted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            toggle("power", "开机启动", isOn: preferences.opensAtLogin) { preferences.setOpensAtLogin($0) }
            if !preferences.loginItemMessage.isEmpty {
                Text(L(preferences.loginItemMessage)).font(.system(size: 12)).foregroundStyle(Color.weaveError)
                Button(L("打开设置")) { SystemSettingsPane.loginItems.open() }
            }
            toggle("bolt", "打开应用后自动连接", isOn: preferences.connectAtLaunch) { preferences.connectAtLaunch = $0 }
            toggle("menubar.rectangle", "菜单栏图标", subtitle: "关闭窗口后继续在后台连接",
                   isOn: preferences.menuBar) { preferences.setMenuBar($0) }
            if preferences.menuBar {
                toggle("macwindow", "启动后收起到菜单栏", isOn: preferences.startInMenu) { preferences.startInMenu = $0 }
            }
            toggle("lock", "应用锁", subtitle: "打开时用触控 ID 或登录密码验证", isOn: preferences.appLock) { value in
                Task { await preferences.setAppLock(value) }
            }
            toggle("arrow.clockwise", "意外断开时自动重连", isOn: preferences.reconnectOnFailure) {
                preferences.reconnectOnFailure = $0
            }
            WeaveRow(title: L("定时断开"), subtitle: model.disconnectAt.map {
                L("到 %@ 为止", $0.formatted(date: .omitted, time: .shortened))
            }, verbatim: true) {
                Image(systemName: "timer")
            } trailing: {
                Menu(L(model.disconnectAt == nil ? "不定时" : "已设置")) {
                    Button(L("不定时")) { model.scheduleDisconnect(minutes: 0) }
                    Button(L("30 分钟后")) { model.scheduleDisconnect(minutes: 30) }
                    Button(L("1 小时后")) { model.scheduleDisconnect(minutes: 60) }
                    Button(L("2 小时后")) { model.scheduleDisconnect(minutes: 120) }
                    Button(L("4 小时后")) { model.scheduleDisconnect(minutes: 240) }
                }
                .fixedSize()
            }
        }
    }

    private var connection: some View {
        WeaveGroup(title: "接管方式") {
            WeaveRow("network", "接管方式", subtitle: model.tunEnabled
                     ? "全设备 TUN：所有应用的流量都经过 Weave"
                     : "系统代理：只覆盖遵循系统代理的应用") {
                WeaveSegments(values: [true, false], title: { $0 ? "TUN" : "系统代理" }, selected: model.tunEnabled) {
                    model.setTunEnabled($0)
                }
                .disabled(model.core.state.isActive)
            }
            toggle("shield", "断网保护", subtitle: "核心意外停止时，阻止流量绕过代理；仅 TUN 模式",
                   isOn: preferences.killSwitch) { model.setKillSwitch($0) }
                .disabled(!model.tunEnabled)
            CoreServiceSettingsView(core: model.core, manager: model.core.serviceManager)
                .padding(.vertical, 8)
        }
    }

    private var network: some View {
        WeaveGroup(title: "DNS 与连接") {
            WeaveRow("server.rack", "DNS") {
                Picker("", selection: Binding(get: { model.routing.dns },
                                              set: { value in model.updateRouting { $0.dns = value } })) {
                    ForEach(RoutingSettings.DNS.allCases, id: \.self) { Text(L($0.title)).tag($0) }
                }
                .labelsHidden()
                .fixedSize()
            }
            if model.routing.dns == .custom {
                CustomDNSField(model: model)
            }
            if model.routing.dns == .family {
                routing("play.rectangle", "YouTube 限制模式", "随家庭过滤开启，隐藏部分视频和评论", \.restrictYouTube)
            }
            routing("bolt.horizontal", "DNS 优先使用 HTTP/3", nil, \.preferH3)
            toggle("6.circle", "IPv6", subtitle: "关闭后拒绝 IPv6 连接", isOn: model.routing.ipv6) { value in
                model.updateRouting { $0.ipv6 = value }
            }
            toggle("video.slash", "阻止 UDP STUN", subtitle: "减少浏览器泄露真实地址，可能影响通话",
                   isOn: model.routing.blockSTUN) { value in
                model.updateRouting { $0.blockSTUN = value }
            }
            routing("bolt.slash", "阻止经过代理的 QUIC", "网页改走 TCP；视频卡顿或节点不支持 UDP 时可开启", \.blockQUIC)
            WeaveRow("arrow.triangle.branch", "自动节点策略") {
                Picker("", selection: Binding(get: { model.routing.strategy },
                                              set: { value in model.updateRouting { $0.strategy = value } })) {
                    ForEach(RoutingSettings.Strategy.allCases, id: \.self) { Text(L($0.title)).tag($0) }
                }
                .labelsHidden()
                .fixedSize()
            }
            PortField(model: model, core: model.core)
            ExclusionsField(model: model)
        }
    }

    private func routing(_ symbol: String, _ title: String, _ subtitle: String?,
                         _ key: WritableKeyPath<RoutingSettings, Bool> & Sendable) -> some View {
        toggle(symbol, title, subtitle: subtitle, isOn: model.routing[keyPath: key]) { value in
            model.updateRouting { $0[keyPath: key] = value }
        }
    }

    private var about: some View {
        WeaveGroup(title: "关于") {
            value("number", "版本", Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "开发构建")
            value("cpu", "架构", "Apple Silicon arm64")
            value("lock.fill", "本地存储", "Keychain + AES-256-GCM")
            WeaveRow("chevron.left.forwardslash.chevron.right", "源代码", subtitle: "GPL-3.0") {
                Link("GitHub", destination: URL(string: "https://github.com/sundaysebasidian-byte/weave-client")!)
                    .font(.system(size: 13))
            }
        }
    }

    private func value(_ symbol: String, _ title: String, _ text: String) -> some View {
        WeaveRow(symbol, title) {
            Text(L(text)).font(.system(size: 13)).foregroundStyle(Color.weaveMuted)
        }
    }

    private func toggle(_ symbol: String, _ title: String, subtitle: String? = nil, isOn: Bool,
                        set: @escaping @MainActor @Sendable (Bool) -> Void) -> some View {
        WeaveRow(symbol, title, subtitle: subtitle) {
            Toggle(L(title), isOn: Binding(get: { isOn }, set: { value in set(value) }))
                .toggleStyle(.switch)
                .labelsHidden()
        }
    }
}

private struct UpdateSettings: View {
    @ObservedObject var updater: AppUpdater

    var body: some View {
        WeaveGroup(title: "应用更新") {
            WeaveRow("arrow.triangle.2.circlepath", "自动更新", subtitle: "发现新版本后自动下载并校验签名") {
                Toggle(L("自动更新"), isOn: $updater.automatic).toggleStyle(.switch).labelsHidden()
            }
            WeaveRow(title: L("当前版本 %@", AppUpdater.currentVersion), subtitle: status, verbatim: true) {
                Image(systemName: "shippingbox")
            } trailing: {
                switch updater.state {
                case .ready:
                    Button(L("重启并安装")) { updater.installAndRestart() }.buttonStyle(.weavePrimary)
                case .available:
                    Button(L("打开下载页")) { updater.openReleasePage() }.buttonStyle(.weavePrimary)
                case .checking, .downloading:
                    ProgressView().controlSize(.small)
                default:
                    Button(L("检查更新")) { Task { await updater.check() } }
                }
            }
            if FileManager.default.fileExists(atPath: AppUpdater.previousFolder.path) {
                WeaveRow("clock.arrow.circlepath", "上一版安装副本") {
                    Button(L("打开文件夹")) { updater.revealPrevious() }
                }
            }
        }
    }

    private var status: String? {
        switch updater.state {
        case .idle: nil
        case .checking: L("正在检查")
        case .upToDate: L("已是最新版本")
        case let .downloading(version): L("正在下载 %@", version)
        case let .ready(version): L("%@ 已下载，重启后生效", version)
        case let .available(version): L("有新版本 %@", version)
        case let .failed(message): message
        }
    }
}

private struct CustomDNSField: View {
    let model: AppModel
    @State private var value = ""
    @State private var problem = false

    var body: some View {
        HStack(spacing: 10) {
            TextField("https://dns.example.com/dns-query", text: $value)
                .textFieldStyle(.plain)
                .font(.system(size: 12, design: .monospaced))
                .padding(.horizontal, 11)
                .frame(height: 32)
                .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 10))
                .onSubmit(save)
            Button(L("保存"), action: save)
        }
        .padding(.vertical, 6)
        .onAppear { value = model.routing.customDNS }
        if problem {
            Text(L("自定义 DNS 需要 https:// 或 tls:// 地址")).font(.system(size: 12)).foregroundStyle(Color.weaveError)
        }
    }

    private func save() {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        problem = !RoutingBuilder.validDNS(trimmed)
        if !problem { model.updateRouting { $0.customDNS = trimmed } }
    }
}

/// The local port, for terminals and programs that take a proxy address of their own.
private struct PortField: View {
    let model: AppModel
    @ObservedObject var core: MihomoController
    @State private var value = ""
    @State private var problem = false

    var body: some View {
        WeaveRow("number", "固定本地端口", subtitle: "终端和开发工具可以一直用同一个地址；留空为自动") {
            if let port = core.localPort {
                WeaveIconButton(symbol: "terminal", label: "复制终端代理命令") {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(Self.command(port), forType: .string)
                }
            }
            SheetField(prompt: L("自动"), text: $value, monospaced: true)
                .frame(width: 118)
                .onSubmit(save)
            Button(L("保存"), action: save)
        }
        .onAppear { value = model.routing.fixedPort.map(String.init) ?? "" }
        if problem {
            Text(L("固定端口应为 1024-65535")).font(.system(size: 12)).foregroundStyle(Color.weaveError)
        }
    }

    static func command(_ port: UInt16) -> String {
        "export https_proxy=http://127.0.0.1:\(port) http_proxy=http://127.0.0.1:\(port) all_proxy=socks5://127.0.0.1:\(port)"
    }

    private func save() {
        let text = value.trimmingCharacters(in: .whitespaces)
        let port = UInt16(text)
        problem = !text.isEmpty && (port ?? 0) < 1024
        if !problem { model.updateRouting { $0.fixedPort = text.isEmpty ? nil : port } }
    }
}

private struct ExclusionsField: View {
    let model: AppModel
    @State private var value = ""
    @State private var problem: String?

    var body: some View {
        WeaveRow("arrow.uturn.right", "TUN 排除网段", subtitle: "这些网段不进入 TUN，适合公司内网或 Tailscale；用逗号分隔") {
            Button(L("保存"), action: save)
        }
        SheetField(prompt: "10.0.0.0/8, 100.64.0.0/10", text: $value, monospaced: true)
            .onSubmit(save)
            .padding(.bottom, 6)
            .onAppear { value = model.routing.tunExclusions.joined(separator: ", ") }
        if let problem {
            Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError)
        }
    }

    private func save() {
        do {
            var networks: [String] = []
            for part in value.split(whereSeparator: { ",，;； \n\t".contains($0) }) {
                let network = try CoreConfiguration.exclusion(String(part))
                if !networks.contains(network) { networks.append(network) }
            }
            guard networks.count <= RoutingPlan.maxExclusions else { throw WeaveMacError.message("数量超过上限") }
            value = networks.joined(separator: ", ")
            problem = nil
            model.updateRouting { $0.tunExclusions = networks }
        } catch { problem = describe(error) }
    }
}

extension Color {
    init(hex: UInt32) {
        self.init(.sRGB, red: Double(hex >> 16 & 0xFF) / 255, green: Double(hex >> 8 & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255)
    }
}

struct CoreServiceSettingsView: View {
    @ObservedObject var core: MihomoController
    @ObservedObject var manager: CoreServiceManager

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(L(manager.message)).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
            HStack {
                if manager.status != .enabled {
                    Button(L(manager.status == .outdated ? "更新 TUN 服务" : "安装 TUN 服务")) { Task { await manager.enable() } }
                        .disabled(!manager.identityValid || manager.busy || core.state.isActive)
                }
                if manager.status != .notInstalled {
                    Button(L("卸载 TUN 服务")) { Task { await core.disableService() } }
                        .disabled(manager.busy || core.state == .starting || core.state == .stopping)
                }
                Button(L("刷新状态")) { manager.refresh() }.disabled(manager.busy)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            manager.refresh()
        }
    }
}
