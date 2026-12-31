import Foundation
import WeaveImport

/// The user's configuration override. It may hold passwords, so it lives in the keychain.
struct OverrideSettings: Codable, Equatable, Sendable {
    var enabled = false
    var text = ""

    /// What a session applies.
    var active: String? {
        enabled && !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? text : nil
    }
}

/// Installed policy modules, stored the way Android backs them up. Every load checks them again.
struct PolicyStore: Sendable {
    struct Row: Codable, Sendable {
        var payload: String
        var active: Bool

        init(_ pack: PolicyPack) {
            payload = pack.encoded()
            active = pack.active
        }

        var pack: PolicyPack? {
            var pack = try? PolicyPack.decode(payload)
            pack?.active = active
            return pack
        }
    }

    static let maxPacks = 16
    let file: URL

    init(file: URL? = nil) {
        self.file = file ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)
            .first!.appendingPathComponent("Weave/policy-packs.json")
    }

    func load() -> [PolicyPack] {
        guard let data = try? Data(contentsOf: file), let rows = try? JSONDecoder().decode([Row].self, from: data) else { return [] }
        return rows.compactMap(\.pack)
    }

    func save(_ packs: [PolicyPack]) throws {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true,
                                                attributes: [.posixPermissions: 0o700])
        try JSONEncoder().encode(packs.map(Row.init)).write(to: file, options: .atomic)
    }

    /// Restoring never replaces a module with an older one, other content under the same version,
    /// or another publisher's.
    static func merged(_ installed: [PolicyPack], restoring: [PolicyPack]) -> (packs: [PolicyPack], refused: Int) {
        var packs = installed, refused = 0
        for pack in restoring {
            guard let index = packs.firstIndex(where: { $0.id == pack.id }) else {
                if packs.count < maxPacks { packs.append(pack) } else { refused += 1 }
                continue
            }
            let old = packs[index]
            if let signed = old.signature, pack.signature?.publicKey != signed.publicKey { refused += 1 }
            else if pack.version < old.version || (pack.version == old.version && pack.sha256 != old.sha256) { refused += 1 }
            else { packs[index] = pack }
        }
        return (packs, refused)
    }
}
