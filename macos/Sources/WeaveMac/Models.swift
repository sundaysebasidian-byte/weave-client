import Foundation

struct MacSubscription: Codable, Identifiable, Hashable, Sendable {
    var id: UUID
    var name: String
    var source: String
    var payload: String
    var nodeCount: Int
    var updatedAt: Date
}

struct TransferSubscription: Equatable, Sendable {
    let name: String
    let source: String
    let payload: String
}

enum MacConnectionState: String {
    case stopped = "未连接"
    case starting = "启动中"
    case stopping = "恢复网络设置中"
    case tun = "全设备 TUN"
    case localProxy = "本地代理"
    case failed = "错误"
}

extension MacConnectionState {
    var isActive: Bool { isConnected || self == .starting || self == .stopping }

    var isConnected: Bool { self == .tun || self == .localProxy }
}

enum ExitLatency: Equatable {
    case unknown, measuring, failed
    case milliseconds(Int)
}

struct LiveReading: Equatable {
    var upload = 0
    var download = 0
    var latency = ExitLatency.unknown
    /// Recent totals for the sparkline, oldest first.
    var history: [Int] = []

    mutating func record(upload: Int, download: Int) {
        self.upload = upload
        self.download = download
        history.append(upload + download)
        if history.count > 40 { history.removeFirst(history.count - 40) }
    }
}
