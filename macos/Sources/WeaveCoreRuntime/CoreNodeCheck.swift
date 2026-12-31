import Foundation

/// Asks the bundled core which nodes it refuses, such as a malformed UUID or an unknown cipher.
/// One of them would otherwise keep the whole subscription from connecting.
package enum CoreNodeCheck {
    /// The payload without the refused nodes, and their names. When the core gives no usable
    /// answer in time the rest is kept as it is; connecting still checks the configuration.
    package static func screen(_ payload: String, executable: URL, root: URL = RuntimeDirectory.defaultRoot,
                               limit: TimeInterval = 20) throws -> (payload: String, refused: [String]) {
        let provider = try ProviderSecurity.prepare(payload)
        let directory = try RuntimeDirectory(root: root)
        defer { _ = try? directory.removeAfterCoreExit() }
        try provider.writeMaterials(to: directory)
        let config = directory.url.appendingPathComponent("config.yaml")
        var pending = Array(zip(provider.names, provider.proxies))
        var refused: [String] = []
        let deadline = Date().addingTimeInterval(limit)
        while !pending.isEmpty, deadline.timeIntervalSinceNow > 0 {
            let yaml = "mode: direct\nrules: ['MATCH,DIRECT']\n" + (try ProviderSecurity.serialize(pending.map(\.1)))
            try Data(yaml.utf8).write(to: config, options: .atomic)
            try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: config.path)
            let result = try BoundedCommand.output(executable: executable.path, arguments: ["-t", "-d", directory.url.path, "-f", config.path],
                                                   timeout: max(1, deadline.timeIntervalSinceNow))
            guard result.status != 0, let index = refusedIndex(result.text), pending.indices.contains(index) else { break }
            refused.append(pending[index].0)
            // Everything before it was accepted.
            pending.removeFirst(index + 1)
        }
        guard !refused.isEmpty else { return (payload, []) }
        let document = try ClashProviderDocument(payload)
        // Without these, nodes dialed through them cannot connect either.
        let kept = document.names.filter { !refused.contains($0) }
        let lost = ClashProviderDocument.unreachable(kept, dialers: document.dialers, available: Set(kept))
        guard lost.count < kept.count else { throw WeaveMacError.message("订阅中的节点都含有不支持的协议或选项") }
        refused += kept.filter(lost.contains)
        return (try document.sanitized(excluding: Set(refused)), refused)
    }

    static func refusedIndex(_ output: String) -> Int? {
        output.range(of: #"(?<=\bproxy )\d+(?=: )"#, options: .regularExpression).flatMap { Int(output[$0]) }
    }
}
