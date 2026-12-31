import Foundation
import Testing
@testable import WeaveCoreService

@Suite("Kill switch rules")
struct KillSwitchTests {
    @Test func engagingAddsOnlyItsOwnAnchorAndReleasingGivesEverythingBack() throws {
        try withDirectory { directory in
            let filter = FakeFilter()
            let block = filter.block(directory)
            #expect(!block.isEngaged)
            try block.engage(tunnel: "utun1234", excluding: [])
            #expect(block.isEngaged)
            #expect(filter.anchor.contains("pass quick on utun1234 all"))
            #expect(filter.anchor.contains("block drop out quick all"))
            #expect(filter.enabled)
            // A new session reuses the reference it already holds.
            try block.engage(tunnel: "utun2000", excluding: ["10.20.0.0/16", "2001:db8::/32"])
            let lines = filter.anchor.split(separator: "\n").map(String.init)
            #expect(lines.contains("pass out quick inet from any to 10.20.0.0/16"))
            #expect(lines.contains("pass out quick inet6 from any to 2001:db8::/32"))
            // DNS is refused before any network is let through.
            #expect(lines.firstIndex { $0.contains("port { 53, 853 }") }! < lines.firstIndex { $0.contains("10.20.0.0/16") }!)
            #expect(throws: (any Error).self) { try block.engage(tunnel: "utun2000", excluding: ["0.0.0.0/0"]) }
            #expect(filter.anchor.contains("pass quick on utun2000 all"))
            #expect(filter.commands.filter { $0 == "-E" }.count == 1)
            try block.release()
            #expect(!block.isEngaged && filter.anchor.isEmpty && !filter.enabled)
            #expect(try FileManager.default.contentsOfDirectory(atPath: directory.path).isEmpty)
            #expect(!filter.commands.contains { $0.hasPrefix("-f ") })
        }
    }

    @Test func anEmptyFilterIsLoadedButSomeoneElsesRulesAreLeftAlone() throws {
        try withDirectory { directory in
            let filter = FakeFilter()
            filter.main = "No ALTQ support in kernel\n"
            try filter.block(directory).engage(tunnel: "utun1", excluding: [])
            #expect(filter.commands.contains("-f /etc/pf.conf"))
        }
        try withDirectory { directory in
            let filter = FakeFilter()
            filter.main = "block drop all\n"
            let block = filter.block(directory)
            #expect(throws: (any Error).self) { try block.engage(tunnel: "utun1", excluding: []) }
            #expect(!block.isEngaged && filter.anchor.isEmpty && !filter.enabled)
            #expect(!filter.commands.contains("-f /etc/pf.conf"))
        }
    }

    @Test func rulesRemovedByOthersComeBackAndARestartForgetsThem() throws {
        try withDirectory { directory in
            let filter = FakeFilter()
            try filter.block(directory).engage(tunnel: "utun7", excluding: ["10.20.0.0/16"])
            filter.anchor = ""
            filter.enabled = false
            filter.block(directory).reassert()
            #expect(filter.enabled && filter.anchor.contains("utun7") && filter.anchor.contains("10.20.0.0/16"))
            filter.boot = "second"
            filter.anchor = ""
            filter.enabled = false
            let block = filter.block(directory)
            #expect(!block.isEngaged)
            block.reassert()
            #expect(filter.anchor.isEmpty && !filter.enabled)
            #expect(!FileManager.default.fileExists(atPath: directory.appendingPathComponent("block").path))
        }
    }

    private func withDirectory(_ body: (URL) throws -> Void) throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("WeaveBlock-\(UUID())")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        try body(directory)
    }

    private final class FakeFilter: @unchecked Sendable {
        var main = "scrub-anchor \"com.apple/*\" all fragment reassemble\nanchor \"com.apple/*\" all\n"
        var anchor = ""
        var enabled = false
        var boot = "first"
        var commands: [String] = []

        func block(_ directory: URL) -> PacketFilterBlock {
            PacketFilterBlock(directory: directory, pfctl: { try self.run($0) }, boot: { self.boot })
        }

        private func run(_ arguments: [String]) throws -> String {
            commands.append(arguments.joined(separator: " "))
            switch arguments.first {
            case "-sr": return main
            case "-si": return enabled ? "Status: Enabled\n" : "Status: Disabled\n"
            case "-f": main = "anchor \"com.apple/*\" all\n"
            case "-E": enabled = true; return "pf enabled\nToken : 42\n"
            case "-X": #expect(arguments.last == "42"); enabled = false
            case "-a":
                #expect(arguments[1] == "com.apple/000.io.weave.client")
                switch arguments[2] {
                case "-f": anchor = try String(contentsOfFile: arguments[3], encoding: .utf8)
                case "-F": anchor = ""
                default: return anchor
                }
            default: Issue.record("Unexpected pfctl \(arguments)")
            }
            return ""
        }
    }
}
