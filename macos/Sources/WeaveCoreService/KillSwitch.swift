import Darwin
import Foundation
import WeaveCoreBroker
import WeaveCoreRuntime

/// Keeps ordinary programs off the network while the core is not carrying their traffic.
package protocol TunnelBlocking: Sendable {
    var isEngaged: Bool { get }
    /// Blocks everything that leaves outside `tunnel`, apart from the core, the local network, the
    /// networks in `excluding` and address setup.
    func engage(tunnel: String, excluding: [String]) throws
    func release() throws
    /// Puts the rules back if something else removed them.
    func reassert()
}

/// Rules in the packet filter, inside an anchor point macOS already evaluates, so the user's own
/// rules are never rewritten. They do not survive a restart, and the record says which one made them.
package final class PacketFilterBlock: TunnelBlocking, @unchecked Sendable {
    private let record: URL
    private let rules: URL
    private let pfctl: @Sendable ([String]) throws -> String
    private let boot: @Sendable () -> String
    private let lock = NSLock()

    package convenience init(directory: URL) {
        self.init(directory: directory, pfctl: {
            try BoundedCommand.run(executable: "/sbin/pfctl", arguments: $0, timeout: 5)
        }, boot: {
            var size = 0
            sysctlbyname("kern.bootsessionuuid", nil, &size, nil, 0)
            var value = [CChar](repeating: 0, count: max(size, 1))
            sysctlbyname("kern.bootsessionuuid", &value, &size, nil, 0)
            return String(decoding: value.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }, as: UTF8.self)
        })
    }

    init(directory: URL, pfctl: @escaping @Sendable ([String]) throws -> String, boot: @escaping @Sendable () -> String) {
        record = directory.appendingPathComponent(CoreServiceInstallation.blockRecordName)
        rules = directory.appendingPathComponent(CoreServiceInstallation.blockRecordName + ".pf")
        self.pfctl = pfctl
        self.boot = boot
    }

    /// The core runs as root; DNS is refused before the local network is let through.
    static func ruleset(tunnel: String, excluding: [String]) -> String {
        let open = excluding.map { "pass out quick \($0.contains(":") ? "inet6" : "inet") from any to \($0)\n" }.joined()
        return """
        pass quick on lo0 all
        pass quick on \(tunnel) all
        pass out quick proto { tcp, udp } from any to any user root
        block drop out quick proto { tcp, udp } from any to any port { 53, 853 }
        pass out quick inet from any to { 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 169.254.0.0/16, 224.0.0.0/4, 255.255.255.255 }
        pass out quick inet6 from any to { fe80::/10, fc00::/7, ff00::/8 }
        \(open)pass out quick inet proto udp from any port 68 to any port 67
        pass out quick inet6 proto udp from any port 546 to any port 547
        pass out quick inet6 proto icmp6 all
        block drop out quick all

        """
    }

    package var isEngaged: Bool { lock.withLock { current != nil } }

    package func engage(tunnel: String, excluding: [String]) throws {
        let excluding = try excluding.map(CoreConfiguration.exclusion)
        try lock.withLock { try load(tunnel: tunnel, excluding: excluding) }
    }

    package func release() throws {
        try lock.withLock {
            guard FileManager.default.fileExists(atPath: record.path) else { return }
            if let current {
                _ = try pfctl(["-a", CoreServiceInstallation.blockAnchor, "-F", "rules"])
                // Gives up only our own reference; the filter stays on if anyone else holds one.
                _ = try? pfctl(["-X", current.token])
            }
            try? FileManager.default.removeItem(at: rules)
            try FileManager.default.removeItem(at: record)
        }
    }

    package func reassert() {
        lock.withLock {
            guard let current else {
                // Left by an earlier boot, whose rules are gone.
                try? FileManager.default.removeItem(at: record)
                return
            }
            let loaded = (try? pfctl(["-a", CoreServiceInstallation.blockAnchor, "-sr"]))?.contains("block drop") == true
            let enabled = (try? pfctl(["-si"]))?.contains("Status: Enabled") == true
            let reached = (try? pfctl(["-sr"])).map(Self.reachesAnchor) == true
            if !loaded || !enabled || !reached { try? load(tunnel: current.tunnel, excluding: current.excluding) }
        }
    }

    private var current: (token: String, tunnel: String, excluding: [String])? {
        guard let text = try? String(contentsOf: record, encoding: .utf8) else { return nil }
        let fields = text.split(whereSeparator: { $0 == "\t" || $0 == "\n" }).map(String.init)
        guard (3...4).contains(fields.count), fields[0] == boot() else { return nil }
        let excluding = fields.count == 4 ? fields[3].split(separator: ",").map(String.init) : []
        return (fields[1], fields[2], excluding)
    }

    private static func reachesAnchor(_ listing: String) -> Bool {
        listing.split(separator: "\n").contains { $0.hasPrefix("anchor \"com.apple/*\"") }
    }

    private func load(tunnel: String, excluding: [String]) throws {
        guard tunnel.hasPrefix("utun"), tunnel.dropFirst(4).allSatisfy(\.isNumber) else { throw BrokerFailure.blockFailed }
        var listing = try pfctl(["-sr"])
        if !Self.reachesAnchor(listing) {
            let filtering = ["pass", "block", "anchor", "match", "antispoof"]
            // Someone else's rules are not ours to replace.
            guard !listing.split(separator: "\n").contains(where: { line in filtering.contains { line.hasPrefix($0) } }) else {
                throw BrokerFailure.blockFailed
            }
            _ = try pfctl(["-f", "/etc/pf.conf"])
            listing = try pfctl(["-sr"])
            guard Self.reachesAnchor(listing) else { throw BrokerFailure.blockFailed }
        }
        try Data(Self.ruleset(tunnel: tunnel, excluding: excluding).utf8).write(to: rules, options: .atomic)
        _ = try pfctl(["-a", CoreServiceInstallation.blockAnchor, "-f", rules.path])
        var held = current?.token
        if held != nil, try pfctl(["-si"]).contains("Status: Enabled") == false { held = nil }
        if held == nil {
            let output = try pfctl(["-E"])
            held = output.split(separator: "\n").first { $0.hasPrefix("Token") }?
                .split(separator: ":").last.map { $0.trimmingCharacters(in: .whitespaces) }
        }
        guard let token = held, !token.isEmpty, token.allSatisfy(\.isNumber) else {
            _ = try? pfctl(["-a", CoreServiceInstallation.blockAnchor, "-F", "rules"])
            throw BrokerFailure.blockFailed
        }
        try Data((([boot(), token, tunnel] + (excluding.isEmpty ? [] : [excluding.joined(separator: ",")])).joined(separator: "\t") + "\n").utf8).write(to: record, options: .atomic)
    }
}
