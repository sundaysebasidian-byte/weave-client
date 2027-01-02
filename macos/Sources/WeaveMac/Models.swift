import Foundation
import WeaveImport

/// Text that is read only now and then, held compressed. A provider's content runs to megabytes and
/// stays in the library for as long as the app runs. Equal means the same bytes, which a String does
/// not promise: canonically equivalent characters can spell two different passwords.
struct PackedText: Codable, Hashable, Sendable {
    private let bytes: Data
    private let packed: Bool
    /// The length of the text itself.
    let utf8Count: Int

    init(_ text: String) {
        let plain = Data(text.utf8)
        utf8Count = plain.count
        if plain.count > 4096, let smaller = try? (plain as NSData).compressed(using: .lzfse) as Data, smaller.count < plain.count {
            bytes = smaller
            packed = true
        } else {
            bytes = plain
            packed = false
        }
    }

    var text: String {
        guard packed else { return String(decoding: bytes, as: UTF8.self) }
        // Written by this process moments ago, so it always reads back.
        return String(decoding: try! (bytes as NSData).decompressed(using: .lzfse) as Data, as: UTF8.self)
    }

    init(from decoder: Decoder) throws { self.init(try decoder.singleValueContainer().decode(String.self)) }

    func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(text)
    }
}

struct MacSubscription: Codable, Identifiable, Hashable, Sendable {
    var id: UUID
    var name: String
    var source: String
    private(set) var content: PackedText
    var nodeCount: Int
    var updatedAt: Date
    // Optional so libraries written before these existed still open.
    var options: SubscriptionOptions?
    var usage: SubscriptionUsage?
    /// The content before the last update, kept for going back.
    private(set) var earlier: PackedText?
    var checkedAt: Date?
    /// The update interval the provider asks for.
    var serverHours: Int?
    /// Why the last automatic update was not applied.
    var updateNote: String?

    private enum CodingKeys: String, CodingKey {
        case id, name, source, content = "payload", nodeCount, updatedAt, options, usage, earlier = "previous"
        case checkedAt, serverHours, updateNote
    }

    init(id: UUID, name: String, source: String, payload: String, nodeCount: Int, updatedAt: Date,
         options: SubscriptionOptions? = nil, usage: SubscriptionUsage? = nil, previous: String? = nil,
         checkedAt: Date? = nil, serverHours: Int? = nil, updateNote: String? = nil) {
        self.id = id
        self.name = name
        self.source = source
        content = PackedText(payload)
        self.nodeCount = nodeCount
        self.updatedAt = updatedAt
        self.options = options
        self.usage = usage
        earlier = previous.map(PackedText.init)
        self.checkedAt = checkedAt
        self.serverHours = serverHours
        self.updateNote = updateNote
    }

    /// Unpacked on every read; take it once where it is used more than once.
    var payload: String {
        get { content.text }
        set { content = PackedText(newValue) }
    }

    var previous: String? {
        get { earlier?.text }
        set { earlier = newValue.map(PackedText.init) }
    }

    var canGoBack: Bool { earlier != nil }

    /// New content; what was there becomes the version to go back to.
    mutating func replaceContent(_ payload: String, nodeCount: Int) {
        earlier = content
        content = PackedText(payload)
        self.nodeCount = nodeCount
    }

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
