import Foundation

/// The wire format and arithmetic behind the line tools, kept apart from the sockets.
public enum STUN {
    private static let cookie: [UInt8] = [0x21, 0x12, 0xA4, 0x42]

    /// A binding request with a twelve byte transaction identifier.
    public static func request(_ id: [UInt8]) -> [UInt8] {
        [0x00, 0x01, 0x00, 0x00] + cookie + id.prefix(12)
    }

    /// The address a server saw, as "host:port", from a matching binding response.
    public static func mappedAddress(_ data: [UInt8], id: [UInt8]) -> String? {
        guard data.count >= 20, data[0] == 0x01, data[1] == 0x01, Array(data[4..<8]) == cookie,
              Array(data[8..<20]) == Array(id.prefix(12)) else { return nil }
        let end = min(data.count, 20 + (Int(data[2]) << 8 | Int(data[3])))
        var at = 20
        var plain: String?
        while at + 4 <= end {
            let type = Int(data[at]) << 8 | Int(data[at + 1]), length = Int(data[at + 2]) << 8 | Int(data[at + 3])
            guard at + 4 + length <= end else { return plain }
            let body = Array(data[(at + 4)..<(at + 4 + length)])
            if type == 0x0020, let value = address(body, mask: cookie + id.prefix(12)) { return value }
            if type == 0x0001, plain == nil { plain = address(body, mask: nil) }
            at += 4 + (length + 3) / 4 * 4
        }
        return plain
    }

    private static func address(_ body: [UInt8], mask: [UInt8]?) -> String? {
        guard body.count >= 8 else { return nil }
        var port = Int(body[2]) << 8 | Int(body[3])
        var bytes = Array(body[4...])
        if let mask {
            port ^= 0x2112
            for index in bytes.indices where index < mask.count { bytes[index] ^= mask[index] }
        }
        switch body[1] {
        case 0x01 where bytes.count == 4:
            return "\(bytes.map(String.init).joined(separator: ".")):\(port)"
        case 0x02 where bytes.count == 16:
            let groups = stride(from: 0, to: 16, by: 2).map { String(Int(bytes[$0]) << 8 | Int(bytes[$0 + 1]), radix: 16) }
            return "[\(groups.joined(separator: ":"))]:\(port)"
        default:
            return nil
        }
    }
}

/// Summary of repeated round trips; nil entries are lost ones.
public struct LatencySummary: Equatable, Sendable {
    public var median = 0
    public var best = 0
    public var worst = 0
    public var jitter = 0
    public var lost = 0
    public var total = 0

    public init(_ samples: [Int?]) {
        let answered = samples.compactMap { $0 }
        total = samples.count
        lost = total - answered.count
        guard !answered.isEmpty else { return }
        let sorted = answered.sorted()
        best = sorted[0]
        worst = sorted[sorted.count - 1]
        median = sorted[sorted.count / 2]
        // Mean change between consecutive answers.
        let steps = zip(answered, answered.dropFirst()).map { abs($1 - $0) }
        jitter = steps.isEmpty ? 0 : steps.reduce(0, +) / steps.count
    }
}

/// Bytes per day, per program and per exit, as far as the running connections show them.
public struct TrafficLedger: Codable, Equatable, Sendable {
    public struct Day: Codable, Equatable, Sendable {
        public var upload: Int64 = 0
        public var download: Int64 = 0
        public var apps: [String: Int64] = [:]
        public var exits: [String: Int64] = [:]
        public var total: Int64 { TrafficLedger.saturatingSum(upload, download) }
        public init() {}
    }

    public static let keptDays = 90
    private static let maxNames = 200

    public var days: [String: Day] = [:]

    public init() {}

    public static func saturatingSum(_ a: Int64, _ b: Int64) -> Int64 {
        let sum = max(0, a).addingReportingOverflow(max(0, b))
        return sum.overflow ? Int64.max : sum.partialValue
    }

    public mutating func add(day: String, upload: Int64, download: Int64, limit: Int? = TrafficLedger.keptDays) {
        var value = days[day, default: Day()]
        value.upload = Self.saturatingSum(value.upload, upload)
        value.download = Self.saturatingSum(value.download, download)
        days[day] = value
        prune(before: nil, limit: limit)
    }

    /// Retention is chosen by the caller. Nil retains all recorded dates.
    @discardableResult public mutating func prune(before cutoff: String?, limit: Int? = nil) -> Bool {
        let count = days.count
        if let cutoff {
            let expired = days.keys.filter { $0 < cutoff }
            for day in expired { days[day] = nil }
        }
        if let limit, days.count > max(0, limit) {
            let expired = days.keys.sorted().prefix(days.count - max(0, limit))
            for day in expired { days[day] = nil }
        }
        return days.count != count
    }

    public mutating func attribute(day: String, app: String, exit: String, bytes: Int64) {
        attribute(day: day, samples: [(app, exit, bytes)])
    }

    /// A complete snapshot changes the day's dictionaries in one pass.
    public mutating func attribute(day: String, samples: [(app: String, exit: String, bytes: Int64)]) {
        guard !samples.isEmpty else { return }
        var value = days[day, default: Day()]
        for sample in samples where sample.bytes > 0 {
            for (name, path) in [(sample.app, \Day.apps), (sample.exit, \Day.exits)] where !name.isEmpty {
                let key = value[keyPath: path][name] != nil || value[keyPath: path].count < Self.maxNames ? name : "…"
                value[keyPath: path][key] = Self.saturatingSum(value[keyPath: path][key] ?? 0, sample.bytes)
            }
        }
        days[day] = value
    }

    /// Today is far above the recent norm: at least a gigabyte and three times the week's average.
    public func unusual(today: String) -> Bool {
        guard let now = days[today], now.total >= 1 << 30 else { return false }
        let before = days.keys.filter { $0 < today }.sorted().suffix(7).map { days[$0]!.total }
        guard before.count >= 3 else { return false }
        return Double(now.total) > 3 * before.map { Double($0) }.reduce(0, +) / Double(before.count)
    }

    public func csv() -> String {
        var lines = ["date,upload_bytes,download_bytes"]
        for day in days.keys.sorted() { lines.append("\(day),\(days[day]!.upload),\(days[day]!.download)") }
        lines.append("")
        lines.append("date,kind,name,bytes")
        for day in days.keys.sorted() {
            for (kind, values) in [("app", days[day]!.apps), ("exit", days[day]!.exits)] {
                for (name, bytes) in values.sorted(by: { $0.value > $1.value }) {
                    lines.append("\(day),\(kind),\(Self.field(name)),\(bytes)")
                }
            }
        }
        return lines.joined(separator: "\n") + "\n"
    }

    /// Quoted, and never starting a spreadsheet formula.
    private static func field(_ value: String) -> String {
        let safe = value.first.map { "=+-@\t\r".contains($0) } == true ? "'" + value : value
        return "\"" + safe.replacingOccurrences(of: "\"", with: "\"\"") + "\""
    }
}
