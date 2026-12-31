import Foundation
import WeaveImport

struct MacSubscription: Codable, Identifiable, Hashable, Sendable {
    var id: UUID
    var name: String
    var source: String
    var payload: String
    var nodeCount: Int
    var updatedAt: Date
    // Optional so libraries written before these existed still open.
    var options: SubscriptionOptions?
    var usage: SubscriptionUsage?
    /// The content before the last update, kept for going back.
    var previous: String?
    var checkedAt: Date?
    /// The update interval the provider asks for.
    var serverHours: Int?
    /// Why the last automatic update was not applied.
    var updateNote: String?

    var settings: SubscriptionOptions { options ?? SubscriptionOptions() }
    var isRemote: Bool { source.lowercased().hasPrefix("https://") }
}

/// The user's own choices about one subscription. They survive updates.
struct SubscriptionOptions: Codable, Hashable, Sendable {
    var userAgent = ""
    /// Nil follows the general setting; zero never updates.
    var updateHours: Int?
    var hiddenWords: [String] = []
    var hidden: Set<String> = []
    var aliases: [String: String] = [:]
    var maxMultiplier: Double?
    var mergeDuplicates = false
    var account: ProfileAccount?

    init() {}

    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        userAgent = try values.decodeIfPresent(String.self, forKey: .userAgent) ?? ""
        updateHours = try values.decodeIfPresent(Int.self, forKey: .updateHours)
        hiddenWords = try values.decodeIfPresent([String].self, forKey: .hiddenWords) ?? []
        hidden = try values.decodeIfPresent(Set<String>.self, forKey: .hidden) ?? []
        aliases = try values.decodeIfPresent([String: String].self, forKey: .aliases) ?? [:]
        maxMultiplier = try values.decodeIfPresent(Double.self, forKey: .maxMultiplier)
        mergeDuplicates = try values.decodeIfPresent(Bool.self, forKey: .mergeDuplicates) ?? false
        account = try values.decodeIfPresent(ProfileAccount.self, forKey: .account)
    }

    /// Printable ASCII, as a request header must be.
    static func validUserAgent(_ value: String) -> Bool {
        value.utf8.count <= 256 && value.utf8.allSatisfy { (32...126).contains($0) } && value == value.trimmingCharacters(in: .whitespaces)
    }
}

/// The sign-in an OpenVPN profile does not contain; kept with the subscription in the encrypted library.
struct ProfileAccount: Codable, Hashable, Sendable {
    var user: String
    var password: String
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

    /// Keep every sample, including leading zeroes. The first segment
    /// matters, but adding points on the same horizontal line does not.
    func changesDisplay(from old: Self) -> Bool {
        guard upload == old.upload, download == old.download, latency == old.latency else { return true }
        guard history != old.history else { return false }
        guard history.count >= 2, old.history.count >= 2, let value = history.first else { return true }
        return !history.allSatisfy { $0 == value } || !old.history.allSatisfy { $0 == value }
    }

    mutating func record(upload: Int, download: Int) {
        self.upload = upload
        self.download = download
        history.append(upload + download)
        if history.count > 40 { history.removeFirst(history.count - 40) }
    }
}

/// The /traffic stream and /connections snapshot expose the same Mihomo totals.
/// Keep the history meaningful while no view needs a per-second stream.
struct TrafficInterval {
    private var last: (upload: UInt64, download: UInt64, time: ContinuousClock.Instant)?

    @discardableResult
    mutating func observe(upload: UInt64, download: UInt64, at time: ContinuousClock.Instant = .now) -> (upload: Int, download: Int)? {
        defer { last = (upload, download, time) }
        guard let last, upload >= last.upload, download >= last.download else { return nil }
        let duration = last.time.duration(to: time).components
        let seconds = Double(duration.seconds) + Double(duration.attoseconds) / 1e18
        guard seconds > 0 else { return nil }
        func rate(_ delta: UInt64) -> Int { Int(min(Double(UInt32.max), (Double(delta) / seconds).rounded())) }
        return (rate(upload - last.upload), rate(download - last.download))
    }
}
