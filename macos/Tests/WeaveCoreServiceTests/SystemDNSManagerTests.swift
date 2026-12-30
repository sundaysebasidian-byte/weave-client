import Foundation
import Testing
@testable import WeaveCoreService

@Suite("System DNS takeover")
struct SystemDNSManagerTests {
    @Test func takesOverEnabledServicesAndRestoresEachOne() throws {
        try withDirectory { directory in
            let system = FakeSystem(["Wi-Fi": [], "USB LAN": ["192.168.1.1", "fe80::1%en5"]])
            let manager = system.manager(directory)
            try manager.takeOver()
            #expect(system.servers == ["Wi-Fi": ["223.5.5.5"], "USB LAN": ["223.5.5.5"]])
            try manager.restore()
            #expect(system.servers == ["Wi-Fi": [], "USB LAN": ["192.168.1.1", "fe80::1%en5"]])
            #expect(!FileManager.default.fileExists(atPath: directory.appendingPathComponent("dns-before").path))
        }
    }

    @Test func keepsASettingChangedByTheUserAndRecoversARecordLeftByACrash() throws {
        try withDirectory { directory in
            let system = FakeSystem(["Wi-Fi": ["192.168.1.1"], "Ethernet": []])
            try system.manager(directory).takeOver()
            system.servers["Wi-Fi"] = ["9.9.9.9"]
            // A new process finds the record of the one that was killed.
            try system.manager(directory).restore()
            #expect(system.servers == ["Wi-Fi": ["9.9.9.9"], "Ethernet": []])
        }
    }

    @Test func aFailedChangeLeavesNothingTakenOver() throws {
        try withDirectory { directory in
            let system = FakeSystem(["A": [], "B": []])
            system.failingService = "B"
            #expect(throws: (any Error).self) { try system.manager(directory).takeOver() }
            #expect(system.servers == ["A": [], "B": []])
        }
    }

    private func withDirectory(_ body: (URL) throws -> Void) throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("WeaveDNS-\(UUID())")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        try body(directory)
    }

    private final class FakeSystem: @unchecked Sendable {
        var servers: [String: [String]]
        var failingService: String?
        init(_ servers: [String: [String]]) { self.servers = servers }

        func manager(_ directory: URL) -> SystemDNSManager {
            SystemDNSManager(directory: directory, networkSetup: { [self] in try run($0) }, flush: {})
        }

        private func run(_ arguments: [String]) throws -> String {
            switch arguments[0] {
            case "-listallnetworkservices":
                return "An asterisk (*) denotes that a network service is disabled.\n"
                    + servers.keys.sorted().joined(separator: "\n") + "\n*Disabled Modem\n"
            case "-getdnsservers":
                let values = servers[arguments[1], default: []]
                return values.isEmpty ? "There aren't any DNS Servers set on \(arguments[1]).\n" : values.joined(separator: "\n") + "\n"
            default:
                if arguments[1] == failingService, arguments[2] != "Empty" { throw CocoaError(.featureUnsupported) }
                servers[arguments[1]] = arguments[2] == "Empty" ? [] : Array(arguments.dropFirst(2))
                return ""
            }
        }
    }
}
