import AppKit
import ServiceManagement
import SwiftUI

/// The places in System Settings Weave may need. macOS lets no app grant these to itself.
enum SystemSettingsPane {
    case loginItems, localNetwork, appManagement

    @MainActor
    func open() {
        switch self {
        case .loginItems: SMAppService.openSystemSettingsLoginItems()
        case .localNetwork: openPrivacy("Privacy_LocalNetwork")
        case .appManagement: openPrivacy("Privacy_AppBundles")
        }
    }

    @MainActor
    private func openPrivacy(_ anchor: String) {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?\(anchor)") {
            NSWorkspace.shared.open(url)
        }
    }
}

/// What has to be allowed, its state where macOS tells, and the way to it.
struct PermissionRows: View {
    @ObservedObject var core: MihomoController
    @ObservedObject var manager: CoreServiceManager
    var showService = true

    var body: some View {
        VStack(spacing: 0) {
            if Self.outsideApplications {
                WeaveRow("folder", "放进“应用程序”", subtitle: "退出 Weave，把它拖进“应用程序”再打开，自动更新才能替换应用") {
                    Button(L("打开文件夹")) { NSWorkspace.shared.open(URL(fileURLWithPath: "/Applications")) }
                }
            }
            if showService {
                WeaveRow("shield.lefthalf.filled", "TUN 服务", subtitle: serviceState) { serviceAction }
            }
            WeaveRow("wifi", "本地网络", subtitle: "局域网传输和局域网内的 WebDAV 需要；系统询问时请选“允许”") {
                Button(L("打开设置")) { SystemSettingsPane.localNetwork.open() }
            }
            WeaveRow("arrow.triangle.2.circlepath", "App 管理", subtitle: "只有自动更新被系统拦下时才需要打开") {
                Button(L("打开设置")) { SystemSettingsPane.appManagement.open() }
            }
        }
        // The user comes back from System Settings with something changed.
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            manager.refresh()
        }
    }

    /// Run from Downloads or a disk image, macOS starts a read-only copy the updater cannot replace.
    private static var outsideApplications: Bool {
        let path = Bundle.main.bundleURL.path
        return path.hasSuffix(".app") && !path.hasPrefix("/Applications/")
            && !path.hasPrefix(NSHomeDirectory() + "/Applications/")
    }

    private var serviceState: String {
        if !manager.identityValid { return "应用没有用证书签名，TUN 服务不可用；本地系统代理仍可使用" }
        if manager.blockedBySystem { return "被系统关闭了：请在“登录项与扩展”里允许 Weave 在后台运行" }
        return switch manager.status {
        case .notInstalled: "安装时输入一次管理员密码"
        case .enabled: "TUN 服务已安装"
        case .outdated: "TUN 服务与当前应用版本不一致，请更新"
        }
    }

    @ViewBuilder private var serviceAction: some View {
        if manager.blockedBySystem {
            Button(L("打开设置")) { SystemSettingsPane.loginItems.open() }.buttonStyle(.weavePrimary)
        } else if manager.status == .enabled {
            Image(systemName: "checkmark.circle.fill").foregroundStyle(Color.weaveTeal)
        } else {
            Button(L(manager.status == .outdated ? "更新 TUN 服务" : "安装 TUN 服务")) { Task { await manager.enable() } }
                .buttonStyle(.weavePrimary)
                .disabled(!manager.identityValid || manager.busy || core.state.isActive)
        }
    }
}

/// Shown once, on the first start.
struct PermissionGuide: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        SheetFrame(title: "开始使用 Weave", width: 520) {
            Text(L("下面几项要你在 macOS 里亲自允许，之后也能在“设置”里找到。"))
                .font(.system(size: 13))
                .foregroundStyle(Color.weaveMuted)
                .fixedSize(horizontal: false, vertical: true)
            Picker(L("接管方式"), selection: Binding(get: { model.tunEnabled }, set: { model.setTunEnabled($0) })) {
                Text(L("全设备 TUN")).tag(true)
                Text(L("系统代理")).tag(false)
            }
            .pickerStyle(.segmented)
            .disabled(model.core.state.isActive || model.core.hasOwnedSession)
            Text(L(model.tunEnabled ? "安装时输入一次管理员密码" : "仅接管遵循系统代理设置的应用，无需安装 TUN 服务"))
                .font(.system(size: 13))
                .foregroundStyle(Color.weaveMuted)
                .fixedSize(horizontal: false, vertical: true)
            PermissionRows(core: model.core, manager: model.core.serviceManager, showService: model.tunEnabled)
            HStack {
                Spacer()
                Button(L("完成")) { dismiss() }.keyboardShortcut(.defaultAction)
            }
        }
    }
}

/// The background service switched off in System Settings would otherwise look like a broken connection.
struct ServiceBlockedNotice: View {
    @ObservedObject var manager: CoreServiceManager

    var body: some View {
        Group {
            if manager.blockedBySystem {
                HStack(spacing: 12) {
                    Text(L("系统关闭了 Weave 的后台服务，TUN 暂时无法使用")).font(.callout)
                    Button(L("打开设置")) { SystemSettingsPane.loginItems.open() }.buttonStyle(.weavePrimary)
                }
                .foregroundStyle(Color.weaveInk)
                .padding(.vertical, 8)
                .padding(.horizontal, 16)
                .weaveRaised(radius: 24)
                .padding(.top, 8)
                .frame(maxWidth: .infinity)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            manager.refresh()
        }
    }
}
