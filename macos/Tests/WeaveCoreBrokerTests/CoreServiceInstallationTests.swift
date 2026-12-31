import Foundation
import Testing
@testable import WeaveCoreBroker

@Suite("Core service installation")
struct CoreServiceInstallationTests {
    @Test func pinnedRequirementIsClosed() throws {
        let sha = String(repeating: "a1", count: 20)
        let requirement = try BrokerIdentity.pinnedCertificateRequirement(sha1: sha, identifier: BrokerIdentity.appIdentifier)
        #expect(requirement.contains("certificate leaf = H\"\(sha)\""))
        #expect(requirement.contains("get-task-allow"))
        #expect(throws: BrokerFailure.self) { try BrokerIdentity.pinnedCertificateRequirement(sha1: "\" or true", identifier: "app") }
        #expect(throws: BrokerFailure.self) { try BrokerIdentity.pinnedCertificateRequirement(sha1: sha, identifier: "app\" or true") }
    }

    @Test func scriptsSurviveHostilePathsThroughBothQuotingLayers() throws {
        let hostile = "/tmp/it's \"here\" $(touch x) `y` \\z/Weave.app"
        let echoed = try run("/bin/sh", ["-c", "printf %s " + CoreServiceInstallation.quoted(hostile)])
        #expect(echoed == hostile)
        let script = CoreServiceInstallation.installScript(sourceBundle: hostile,
            appRequirement: "identifier \"a\"", hostRequirement: "identifier \"b\"")
        for text in [script, CoreServiceInstallation.uninstallScript()] {
            #expect(try run("/bin/sh", ["-n", "-c", text]).isEmpty)
            let literal = CoreServiceInstallation.appleScriptLiteral(text)
            #expect(try run("/usr/bin/osascript", ["-e", "return " + literal]) == text + "\n")
        }
    }

    private func run(_ executable: String, _ arguments: [String]) throws -> String {
        let task = Process()
        let output = Pipe()
        task.executableURL = URL(fileURLWithPath: executable)
        task.arguments = arguments
        task.standardOutput = output
        try task.run()
        let data = output.fileHandleForReading.readDataToEndOfFile()
        // `waitUntilExit` can miss the exit when a task's thread calls it.
        while task.isRunning { Thread.sleep(forTimeInterval: 0.005) }
        #expect(task.terminationStatus == 0)
        // AppleScript returns classic line endings.
        return String(decoding: data, as: UTF8.self).replacingOccurrences(of: "\r", with: "\n")
    }
}
