import Foundation

/// One presentation policy for the main window, menu bar and mini window.
/// It does not alter the actual session, routing, probe, or stop operations.
struct ConnectionPresentation: Equatable {
    let state: MacConnectionState
    let latency: ExitLatency
    let canStop: Bool
    let disabledReason: String?

    init(state: MacConnectionState, latency: ExitLatency, preparing: Bool, ownsSession: Bool,
         managerBusy: Bool, locked: Bool, vaultLoaded: Bool, coreAvailable: Bool,
         nodeCacheLoading: Bool, hasSubscription: Bool, selectionIssue: String?) {
        self.state = preparing ? .starting : state
        self.latency = latency
        canStop = preparing || ownsSession || state == .starting || state.isConnected
        if locked { disabledReason = "Weave 已上锁" }
        else if self.state == .stopping { disabledReason = "正在断开" }
        else if managerBusy { disabledReason = "正在处理 TUN 服务" }
        else if !vaultLoaded { disabledReason = "正在准备订阅" }
        else if canStop { disabledReason = nil } // A failed exit must not prevent stopping an owned session.
        else if !coreAvailable { disabledReason = "内核不可用" }
        else if nodeCacheLoading { disabledReason = "正在准备节点" }
        else if let selectionIssue { disabledReason = selectionIssue }
        else if !hasSubscription { disabledReason = "请选择订阅" }
        else { disabledReason = nil }
    }

    var canToggle: Bool { disabledReason == nil }
    var headline: String { Self.headline(state: state, latency: latency) }
    var note: String? { Self.note(state: state, latency: latency) }
    var action: String { state == .starting ? "取消连接" : canStop ? "断开" : "连接" }

    static func headline(state: MacConnectionState, latency: ExitLatency) -> String {
        switch state {
        case .tun, .localProxy:
            switch latency {
            case .unknown: "已连接 · 待验证"
            case .measuring: "已连接 · 检测中"
            case .failed: "已连接 · 检测失败"
            case .milliseconds: "已连接"
            }
        case .starting: "正在连接"
        case .stopping: "正在断开"
        case .failed: "连接未建立"
        case .stopped: "未连接"
        }
    }

    static func note(state: MacConnectionState, latency: ExitLatency) -> String? {
        guard state.isConnected else { return nil }
        switch latency {
        case .unknown: return "出口尚未验证，可重新检测。"
        case .measuring: return "正在检测出口连通性。"
        case .failed: return "延迟检测失败，连接仍保持。可重新检测或切换节点。"
        case .milliseconds: return nil
        }
    }
}

@MainActor
extension AppModel {
    func connectionPresentation(latency: ExitLatency) -> ConnectionPresentation {
        ConnectionPresentation(state: core.state, latency: latency, preparing: preparingConnection,
                               ownsSession: core.hasOwnedSession, managerBusy: core.serviceManager.busy,
                               locked: preferences.locked, vaultLoaded: vault.isLoaded,
                               coreAvailable: core.coreAvailable, nodeCacheLoading: nodeCacheLoading,
                               hasSubscription: selectedSubscription != nil, selectionIssue: selectionIssue)
    }
}
