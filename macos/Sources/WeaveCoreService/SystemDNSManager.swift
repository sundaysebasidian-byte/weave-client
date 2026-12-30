import Foundation
import WeaveCoreBroker
import WeaveCoreRuntime

/// The core only intercepts DNS that travels through the tunnel. A resolver on the local network
/// does not, so while TUN is up every network service points at a public one, and gets its own
/// setting back afterwards.
package protocol SystemDNSControlling: Sendable {
    func takeOver() throws
    func restore() throws
}

package struct SystemDNSManager: SystemDNSControlling {
    /// Still answers if a crash leaves it in place, unlike an address inside the tunnel.
    static let resolver = CoreServiceInstallation.tunResolver

    private let state: URL
    private let networkSetup: @Sendable ([String]) throws -> String
    private let flush: @Sendable () -> Void

    package init(directory: URL) {
        self.init(directory: directory, networkSetup: {
            try BoundedCommand.run(executable: "/usr/sbin/networksetup", arguments: $0, timeout: 2)
        }, flush: {
            _ = try? BoundedCommand.run(executable: "/usr/bin/dscacheutil", arguments: ["-flushcache"], timeout: 1)
            _ = try? BoundedCommand.run(executable: "/usr/bin/killall", arguments: ["-HUP", "mDNSResponder"], timeout: 1)
        })
    }

    init(directory: URL, networkSetup: @escaping @Sendable ([String]) throws -> String, flush: @escaping @Sendable () -> Void) {
        state = directory.appendingPathComponent(CoreServiceInstallation.dnsRecordName)
        self.networkSetup = networkSetup
        self.flush = flush
    }

    package func takeOver() throws {
        try restore()
        // The first line explains that an asterisk marks a disabled service.
        let services = try networkSetup(["-listallnetworkservices"]).split(separator: "\n").dropFirst()
            .map(String.init).filter { !$0.hasPrefix("*") && !$0.contains("\t") }
        let originals = try services.map { ($0, try servers($0)) }
        // Written before the first change, one service per line, so the uninstaller can read it.
        let text = originals.map { "\($0.0)\t\($0.1.joined(separator: " "))\n" }.joined()
        try Data(text.utf8).write(to: state, options: .atomic)
        do {
            for (name, _) in originals { _ = try networkSetup(["-setdnsservers", name, Self.resolver]) }
        } catch {
            try? restore()
            throw error
        }
        flush()
    }

    package func restore() throws {
        guard FileManager.default.fileExists(atPath: state.path) else { return }
        var failure: (any Error)?
        for line in try String(contentsOf: state, encoding: .utf8).split(separator: "\n") {
            let fields = line.split(separator: "\t", maxSplits: 1).map(String.init)
            guard fields.count == 2 else { continue }
            do {
                // A setting changed since then belongs to whoever changed it.
                guard try servers(fields[0]) == [Self.resolver] else { continue }
                _ = try networkSetup(["-setdnsservers", fields[0]] + fields[1].split(separator: " ").map(String.init))
            } catch { failure = error }
        }
        flush()
        if let failure { throw failure }
        try FileManager.default.removeItem(at: state)
    }

    /// "Empty" is networksetup's own word for "use what the network hands out".
    private func servers(_ service: String) throws -> [String] {
        let lines = try networkSetup(["-getdnsservers", service]).split(separator: "\n").map(String.init)
        // Addresses have no spaces; the "none set" message does.
        let addresses = lines.filter { !$0.contains(" ") }
        return addresses.isEmpty ? ["Empty"] : addresses
    }
}
