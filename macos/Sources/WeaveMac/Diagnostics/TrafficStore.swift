import Foundation
import WeaveCoreBroker
import WeaveImport

/// The legacy count-based limit is retained until the user explicitly chooses
/// a calendar window. Pausing never erases stored history.
enum TrafficRetention: String, CaseIterable, Hashable, Sendable {
    case recentRecords90, days7, days30, days90, days366, paused

    var title: String {
        switch self {
        case .recentRecords90: "最近 90 个记录日"
        case .days7: "最近 7 天"
        case .days30: "最近 30 天"
        case .days90: "最近 90 天"
        case .days366: "最近 366 天"
        case .paused: "暂停流量记录"
        }
    }

    var days: Int? {
        switch self {
        case .days7: 7
        case .days30: 30
        case .days90: 90
        case .days366: 366
        default: nil
        }
    }
}

/// Keeps the daily totals on this Mac, built from the running connections.
@MainActor
final class TrafficStore: ObservableObject {
    @Published private(set) var ledger = TrafficLedger()
    @Published private(set) var retention: TrafficRetention
    var recording: Bool { retention != .paused }
    /// Reject an in-flight reading from before a pause/resume or retention change.
    private(set) var policyEpoch: UInt64 = 0
    var onPolicyChanged: () -> Void = {}
    private let defaults: UserDefaults
    private let file: URL
    private let now: () -> Date
    private static let retentionKey = "weave.macos.traffic-retention.v1"
    private let capacity: Int
    private struct Counted {
        var total: Int64
        var seen: UInt64
    }
    /// The top 200 is a sample, not a list of every open connection. Keep bounded
    /// baselines even when an ID disappears. After any eviction, a new ID might
    /// be an old one; baseline only rather than count its history twice.
    private var counted: [String: Counted] = [:]
    private var seen: UInt64 = 0
    private var completeHistory = true
    private var skipTotalsOnce = false
    private var hasObservedTotals = false
    private var totals: (upload: UInt64, download: UInt64) = (0, 0)
    private var saved = Date.distantPast
    private var changed = false
    private var lastPruneDay: String?

    init(directory: URL? = nil, defaults: UserDefaults = .standard,
         capacity: Int = 4096, now: @escaping () -> Date = Date.init) {
        self.defaults = defaults
        self.retention = defaults.string(forKey: Self.retentionKey).flatMap(TrafficRetention.init(rawValue:)) ?? .recentRecords90
        self.capacity = max(1, capacity)
        self.now = now
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)
            .first!.appendingPathComponent("Weave", isDirectory: true)
        file = base.appendingPathComponent("traffic.json")
        if let data = try? Data(contentsOf: file), let value = try? JSONDecoder().decode(TrafficLedger.self, from: data) {
            ledger = value
            // A legacy archive is not pruned just by opening a newer app.
            // Previously chosen calendar retention still applies on startup.
            if retention.days != nil {
                var current = ledger
                let pruned = prune(&current, force: true)
                commit(current, changed: pruned)
            }
        }
    }

    static func day(_ date: Date = Date()) -> String {
        let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    static func cutoff(days: Int, at date: Date = Date()) -> String {
        day(Calendar.current.date(byAdding: .day, value: 1 - days, to: date) ?? date)
    }

    /// The chart has a fixed calendar domain, not an evenly spaced list of
    /// days that happened to contain a sample. Missing days remain unknown.
    static func chartWindow(_ ledger: TrafficLedger, at date: Date = Date())
        -> (days: [String], recorded: [(day: String, value: TrafficLedger.Day)]) {
        let calendar = Calendar.current
        let days = (0..<30).reversed().compactMap { offset in
            calendar.date(byAdding: .day, value: -offset, to: date).map { day($0) }
        }
        return (days, days.compactMap { key in ledger.days[key].map { (key, $0) } })
    }

    func wouldPrune(_ selected: TrafficRetention) -> Bool {
        if let days = selected.days {
            let cutoff = Self.cutoff(days: days, at: now())
            return ledger.days.keys.contains { $0 < cutoff }
        }
        return selected == .recentRecords90 && ledger.days.count > TrafficLedger.keptDays
    }

    func setRetention(_ selected: TrafficRetention) {
        guard retention != selected else { return }
        let wasPaused = !recording
        retention = selected
        defaults.set(selected.rawValue, forKey: Self.retentionKey)
        policyEpoch &+= 1
        if wasPaused && recording {
            // Exclude all traffic accumulated during the pause, including
            // connections absent from the next top-200 snapshot.
            skipTotalsOnce = true
            counted.removeAll(keepingCapacity: true)
            completeHistory = false
        }
        var current = ledger
        let pruned = prune(&current, force: true)
        commit(current, changed: pruned, immediately: true)
        onPolicyChanged()
    }

    private func prune(_ current: inout TrafficLedger, at instant: Date? = nil, force: Bool = false) -> Bool {
        guard recording else { return false }
        let date = instant ?? now(), day = Self.day(date)
        guard force || day != lastPruneDay ||
            (retention == .recentRecords90 && current.days.count > TrafficLedger.keptDays) else { return false }
        lastPruneDay = day
        if let days = retention.days {
            return current.prune(before: Self.cutoff(days: days, at: date))
        } else {
            return current.prune(before: nil, limit: TrafficLedger.keptDays)
        }
    }

    private func commit(_ current: TrafficLedger, changed didChange: Bool, immediately: Bool = false) {
        if didChange {
            ledger = current
            changed = true
        }
        save(every: immediately ? 0 : 60)
    }

    /// Every accepted poll has its own archive ownership generation.
    func record(totalUpload: UInt64, totalDownload: UInt64, epoch: UInt64? = nil) {
        recordSnapshot(totalUpload: totalUpload, totalDownload: totalDownload, connections: nil, epoch: epoch)
    }

    func record(_ connections: [CoreConnection], epoch: UInt64? = nil) {
        guard recording, epoch == nil || epoch == policyEpoch else { return }
        let instant = now(), day = Self.day(instant)
        var current = ledger
        let attributed = attribute(connections, into: &current, day: day)
        let pruned = prune(&current, at: instant)
        commit(current, changed: attributed || pruned)
    }

    func recordSnapshot(totalUpload: UInt64, totalDownload: UInt64,
                        connections: [CoreConnection]?, epoch: UInt64? = nil) {
        guard recording, epoch == nil || epoch == policyEpoch else { return }
        let instant = now(), day = Self.day(instant)
        var current = ledger
        var countedBytes = false
        let before = totals
        totals = (totalUpload, totalDownload)
        hasObservedTotals = true
        if skipTotalsOnce {
            skipTotalsOnce = false
        } else {
            // A smaller cumulative total is a new core. Clear the old ID ownership.
            let restarted = totalUpload < before.upload || totalDownload < before.download
            if restarted {
                counted.removeAll(keepingCapacity: true)
                completeHistory = true
            }
            let upload = Int64(clamping: restarted ? totalUpload : totalUpload - before.upload)
            let download = Int64(clamping: restarted ? totalDownload : totalDownload - before.download)
            if upload > 0 || download > 0 {
                current.add(day: day, upload: upload, download: download, limit: nil)
                countedBytes = true
            }
        }
        if let connections, attribute(connections, into: &current, day: day) { countedBytes = true }
        let pruned = prune(&current, at: instant)
        commit(current, changed: countedBytes || pruned)
    }

    private func attribute(_ connections: [CoreConnection], into current: inout TrafficLedger, day: String) -> Bool {
        guard !connections.isEmpty else { return false }
        seen &+= 1
        var changes: [(app: String, exit: String, bytes: Int64)] = []
        changes.reserveCapacity(connections.count)
        for connection in connections where !connection.id.isEmpty {
            let sum = connection.upload.addingReportingOverflow(connection.download)
            let total = sum.overflow ? Int64.max : Int64(clamping: sum.partialValue)
            let old = counted[connection.id]
            let baseline = old?.total ?? (completeHistory ? 0 : total)
            counted[connection.id] = Counted(total: max(total, baseline), seen: seen)
            guard total > baseline else { continue }
            let program = connection.process.isEmpty ? "" : ProgramName.of(connection.process).name
            changes.append((program, displayNodeName(connection.exit), total - baseline))
        }
        if counted.count > capacity {
            completeHistory = false
            let oldest = counted.sorted {
                $0.value.seen == $1.value.seen ? $0.key < $1.key : $0.value.seen < $1.value.seen
            }.prefix(counted.count - capacity)
            for item in oldest { counted[item.key] = nil }
        }
        if !changes.isEmpty {
            current.attribute(day: day, samples: changes)
        }
        return !changes.isEmpty
    }

    func sessionStarted() {
        policyEpoch &+= 1
        // A verified new core has no pre-session bytes; old paused baselines
        // must not suppress traffic belonging to this new session.
        counted.removeAll(keepingCapacity: true)
        seen = 0
        completeHistory = true
        skipTotalsOnce = false
        hasObservedTotals = false
        totals = (0, 0)
    }

    func sessionEnded() {
        sessionStarted()
        save(every: 0)
    }

    func clear() {
        // Retire stale in-flight polls. Keep the last known cumulative and per-ID
        // baselines: known connections may keep growing after clear, but an unknown
        // ID may predate it. When no actual total was observed, baseline the next one.
        policyEpoch &+= 1
        if recording {
            if !hasObservedTotals { skipTotalsOnce = true }
            completeHistory = false
        }
        ledger = TrafficLedger()
        changed = true
        onPolicyChanged()
        save(every: 0)
    }

    func save(every seconds: TimeInterval) {
        let elapsed = now().timeIntervalSince(saved)
        guard changed, elapsed < 0 || elapsed >= seconds, let data = try? JSONEncoder().encode(ledger) else { return }
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true,
                                                 attributes: [.posixPermissions: 0o700])
            try data.write(to: file, options: .atomic)
            saved = now()
            changed = false
        } catch {
            // Preserve unsaved data for the next sample and session shutdown.
            changed = true
        }
    }
}

/// The application a program belongs to, or the program's own name.
enum ProgramName {
    static func of(_ path: String) -> (name: String, bundle: String?) {
        guard !path.isEmpty else { return ("", nil) }
        if let range = path.range(of: ".app/") {
            let bundle = String(path[..<range.upperBound].dropLast())
            return (((bundle as NSString).lastPathComponent as NSString).deletingPathExtension, bundle)
        }
        return ((path as NSString).lastPathComponent, nil)
    }
}
