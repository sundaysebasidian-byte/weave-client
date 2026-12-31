import Foundation
import WeaveCoreBroker
import WeaveImport

/// Keeps the daily totals on this Mac, built from the running connections.
@MainActor
final class TrafficStore: ObservableObject {
    @Published private(set) var ledger = TrafficLedger()
    private let file: URL
    /// Bytes already counted for each open connection.
    private var counted: [String: Int64] = [:]
    private var totals: (upload: UInt64, download: UInt64) = (0, 0)
    private var saved = Date.distantPast
    private var changed = false

    init(directory: URL? = nil) {
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)
            .first!.appendingPathComponent("Weave", isDirectory: true)
        file = base.appendingPathComponent("traffic.json")
        if let data = try? Data(contentsOf: file), let value = try? JSONDecoder().decode(TrafficLedger.self, from: data) {
            ledger = value
        }
    }

    static func day(_ date: Date = Date()) -> String {
        let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    /// What the core has carried since it started.
    func record(totalUpload: UInt64, totalDownload: UInt64) {
        let before = totals
        totals = (totalUpload, totalDownload)
        // A smaller total belongs to a core that started again.
        let upload = Int64(clamping: totalUpload >= before.upload ? totalUpload - before.upload : totalUpload)
        let download = Int64(clamping: totalDownload >= before.download ? totalDownload - before.download : totalDownload)
        guard upload > 0 || download > 0 else { return }
        ledger.add(day: Self.day(), upload: upload, download: download)
        changed = true
        save(every: 60)
    }

    func record(_ connections: [CoreConnection]) {
        if connections.isEmpty { counted.removeAll(keepingCapacity: true); return }
        let today = Self.day()
        var attributed = false
        var next: [String: Int64] = [:]
        for connection in connections {
            let sum = connection.upload.addingReportingOverflow(connection.download)
            let total = sum.overflow ? Int64.max : Int64(clamping: sum.partialValue)
            next[connection.id] = total
            let delta = total - (counted[connection.id] ?? 0)
            guard delta > 0 else { continue }
            attributed = true
            let program = connection.process.isEmpty ? "" : ProgramName.of(connection.process).name
            ledger.attribute(day: today, app: program, exit: displayNodeName(connection.exit),
                             bytes: delta)
        }
        counted = next
        if attributed {
            changed = true
            save(every: 60)
        }
    }

    func sessionEnded() {
        counted = [:]
        totals = (0, 0)
        save(every: 0)
    }

    func clear() {
        // Keep live counters as the baseline. A clear must not re-add all
        // bytes of a long-running connection on the next poll.
        ledger = TrafficLedger()
        changed = true
        save(every: 0)
    }

    func save(every seconds: TimeInterval) {
        let elapsed = Date().timeIntervalSince(saved)
        guard changed, elapsed < 0 || elapsed >= seconds, let data = try? JSONEncoder().encode(ledger) else { return }
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true,
                                                 attributes: [.posixPermissions: 0o700])
            try data.write(to: file, options: .atomic)
            saved = Date()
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
