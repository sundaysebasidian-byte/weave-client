import Foundation

/// Downloaded rule lists, one entry per line, beside the other app data.
struct RuleSetStore: Sendable {
    let directory: URL

    init(directory: URL? = nil) {
        self.directory = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)
            .first!.appendingPathComponent("Weave/rule-sets", isDirectory: true)
    }

    private func file(_ id: UUID) -> URL { directory.appendingPathComponent("\(id.uuidString).txt") }

    func save(_ entries: [String], for id: UUID) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                                attributes: [.posixPermissions: 0o700])
        try Data(entries.joined(separator: "\n").utf8).write(to: file(id), options: .atomic)
    }

    func load(_ id: UUID) -> [String]? {
        guard let data = try? Data(contentsOf: file(id)) else { return nil }
        return String(decoding: data, as: UTF8.self).split(separator: "\n").map(String.init)
    }

    func remove(_ id: UUID) { try? FileManager.default.removeItem(at: file(id)) }
}
