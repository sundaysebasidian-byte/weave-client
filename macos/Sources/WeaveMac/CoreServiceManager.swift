import Combine
import Foundation
import ServiceManagement
import WeaveCoreBroker
import WeaveCoreRuntime

typealias CoreServiceStatus = CoreServiceInstallation.Status

@MainActor
protocol CoreServiceRegistration {
    var status: CoreServiceStatus { get }
    func register() async throws
    func unregister() async throws
    /// Installed, but switched off under Login Items in System Settings.
    var blockedBySystem: Bool { get }
}

extension CoreServiceRegistration {
    var blockedBySystem: Bool { false }
}

@MainActor
private struct SystemCoreServiceRegistration: CoreServiceRegistration {
    var status: CoreServiceStatus { CoreServiceInstallation.status(currentBundle: Bundle.main.bundleURL) }
    func register() async throws { try await CoreServiceInstallation.install(bundle: Bundle.main.bundleURL) }
    func unregister() async throws { try await CoreServiceInstallation.uninstall() }
    var blockedBySystem: Bool {
        SMAppService.statusForLegacyPlist(at: URL(fileURLWithPath: CoreServiceInstallation.launchDaemon)) == .requiresApproval
    }
}

@MainActor
final class CoreServiceManager: ObservableObject {
    @Published private(set) var status: CoreServiceStatus = .notInstalled
    @Published private(set) var busy = false
    @Published private(set) var message = ""
    @Published private(set) var identityValid = false
    @Published private(set) var blockedBySystem = false
    private let registration: any CoreServiceRegistration
    private let validateIdentity: () throws -> Void

    init(registration: (any CoreServiceRegistration)? = nil,
         validateIdentity: @escaping () throws -> Void = {
             _ = try BrokerIdentity.productionRequirement(peerIdentifier: BrokerIdentity.serviceName,
                                                          ownIdentifier: BrokerIdentity.appIdentifier)
         }) {
        self.registration = registration ?? SystemCoreServiceRegistration()
        self.validateIdentity = validateIdentity
        refresh()
    }

    func refresh() {
        status = registration.status
        blockedBySystem = status != .notInstalled && registration.blockedBySystem
        do { try validateIdentity(); identityValid = true }
        catch { identityValid = false }
        guard identityValid else {
            message = "应用没有用证书签名，TUN 服务不可用；本地系统代理仍可使用"
            return
        }
        if blockedBySystem {
            message = "被系统关闭了：请在“登录项与扩展”里允许 Weave 在后台运行"
            return
        }
        message = switch status {
        case .notInstalled: "尚未安装 TUN 服务，安装时需要输入管理员密码"
        case .enabled: "TUN 服务已安装"
        case .outdated: "TUN 服务与当前应用版本不一致，请更新"
        }
    }

    func requireEnabled() throws {
        refresh()
        guard !busy else { throw WeaveMacError.message("服务状态正在变更，请稍后再连接") }
        guard identityValid, !blockedBySystem, status == .enabled else { throw WeaveMacError.message(message) }
    }

    func enable() async {
        guard !busy else { return }
        refresh()
        guard identityValid, status != .enabled else { return }
        busy = true
        defer { busy = false }
        do {
            try await registration.register()
            refresh()
        } catch { refresh(); message = L("安装 TUN 服务失败：%@", describe(error)) }
    }

    func disable() async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        do {
            if registration.status != .notInstalled { try await registration.unregister() }
            refresh()
        } catch { refresh(); message = L("卸载 TUN 服务失败：%@", describe(error)) }
    }
}

protocol TunBrokerChannel: Sendable {
    func send(_ request: BrokerRequest) async throws -> BrokerReply
    func close()
}
extension BrokerClient: TunBrokerChannel {}

extension BrokerFailure: LocalizedError {
    public var errorDescription: String? {
        switch self {
        case .busy: "另一连接正在使用 TUN 服务，或上一会话尚在退出"
        case .unauthorized: "TUN 服务身份验证失败，请更新 TUN 服务"
        case .invalidRequest, .invalidProfile: "订阅配置不受 TUN 服务支持，请检查节点配置"
        case .startFailed: "TUN 核心或双栈路由未能就绪"
        case .stopFailed: "TUN 核心尚未确认退出，请重试停止"
        case .dnsFailed: "当前 TUN 会话的 DNS 查询失败"
        case .portInUse: "固定端口已被其他程序占用，请换一个端口或恢复自动"
        case .blockFailed: "无法设置断网保护；系统防火墙可能被其他软件改过，可先关闭断网保护"
        case .unavailable: "TUN 服务不可用，请检查系统设置里的后台项目，或重新安装服务"
        }
    }
}
