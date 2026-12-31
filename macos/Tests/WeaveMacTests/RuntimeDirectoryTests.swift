import WeaveCoreRuntime
import Darwin
import Foundation
import Testing
@testable import WeaveMac

@Suite("Private runtime lifecycle")
struct RuntimeDirectoryTests {
    @Test(arguments: [true, false]) func coreAcceptsGeneratedConfiguration(fixed: Bool) throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let runtime = try CoreRuntime.prepare(provider: subscription.payload, selectedNodeName: fixed ? "Fixture" : nil, enableTun: false, root: root)
        defer { _ = try? runtime.directory.removeAfterCoreExit() }
        let process = Process()
        let output = Pipe()
        process.executableURL = coreExecutable
        process.arguments = ["-t", "-d", runtime.directory.url.path, "-f", runtime.directory.url.appendingPathComponent("config.yaml").path]
        process.standardOutput = output
        process.standardError = output
        try process.run()
        let diagnostics = output.fileHandleForReading.readDataToEndOfFile()
        process.waitForExit()
        #expect(process.terminationStatus == 0, Comment(rawValue: String(decoding: diagnostics, as: UTF8.self)))
    }
    @Test func sessionsArePrivateAndActiveLeasesCannotBeReclaimed() throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let runtime = try CoreRuntime.prepare(provider: subscription.payload, selectedNodeName: "Fixture", enableTun: false, root: root)
        #expect(try RuntimeDirectory.reclaimOrphans(root: root) == 0)
        #expect(runtime.mixedPort != runtime.controllerPort)
        let config = runtime.directory.url.appendingPathComponent("config.yaml")
        let mode = try FileManager.default.attributesOfItem(atPath: config.path)[.posixPermissions] as? NSNumber
        #expect(mode?.intValue == 0o600)
        let dirMode = try FileManager.default.attributesOfItem(atPath: runtime.directory.url.path)[.posixPermissions] as? NSNumber
        #expect(dirMode?.intValue == 0o700)
        let yaml = try String(contentsOf: config, encoding: .utf8)
        #expect(yaml.contains(runtime.secret))
        #expect(!yaml.contains("health-check:"))
        #expect(!yaml.contains("type: url-test"))
        #expect(try runtime.directory.removeAfterCoreExit())
        #expect(!FileManager.default.fileExists(atPath: config.path))
    }

    @Test func childLeaseSurvivesParentHandleAndAllowsLaterRecovery() async throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let directory = try RuntimeDirectory(root: root)
        let child = Process()
        child.executableURL = URL(fileURLWithPath: "/bin/sleep")
        child.arguments = ["5"]
        child.standardInput = directory.lease
        try child.run()
        defer { if child.isRunning { child.terminate(); child.waitForExit() } }
        try directory.lease.close() // Simulates loss of the parent process's lease.
        #expect(try RuntimeDirectory.reclaimOrphans(root: root) == 0)
        child.terminate()
        child.waitForExit()
        // Tests that start a core run in parallel. A process being spawned holds a copy of every
        // descriptor, close-on-exec ones too, until its exec finishes, so the lock can outlive the child
        // briefly. A leaked lease would keep it for good and still fail here.
        var reclaimed = 0
        for _ in 0..<200 {
            reclaimed = try RuntimeDirectory.reclaimOrphans(root: root)
            if reclaimed > 0 { break }
            try await Task.sleep(for: .milliseconds(50))
        }
        #expect(reclaimed == 1)
    }

    /// The exit can be reported before the child can be reaped, most often when many end at once.
    /// Losing track of one would leave the session unable to stop.
    @Test func everyExitIsConfirmed() async throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let runtime = try CoreRuntime.prepare(provider: subscription.payload, selectedNodeName: "Fixture", enableTun: false, root: root)
        for _ in 0..<20 {
            try await withThrowingTaskGroup(of: Int32.self) { group in
                for _ in 0..<20 {
                    group.addTask {
                        try await CoreProcess(executable: URL(fileURLWithPath: "/usr/bin/true"), runtime: runtime, onExit: {})
                            .waitForExit(timeout: .seconds(10))
                    }
                }
                for try await status in group { #expect(status == 0) }
            }
        }
        #expect(try runtime.directory.removeAfterCoreExit())
    }

    @Test func recoveryPreservesUnknownFilesAndLinks() throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let directory = try RuntimeDirectory(root: root)
        try Data("keep".utf8).write(to: directory.url.appendingPathComponent("user-data"))
        #expect(try directory.removeAfterCoreExit() == false)
        try directory.lease.close()
        #expect(try RuntimeDirectory.reclaimOrphans(root: root) == 0)
        #expect(FileManager.default.fileExists(atPath: directory.url.appendingPathComponent("user-data").path))
    }

    @Test @MainActor func actualCoreConfigAndLocalLifecycle() async throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let core = try controller(root: root)
        core.start(subscriptions: [subscription], selectedSubscriptionID: subscription.id, selectedNodeName: "Fixture", availableNodeNames: ["Fixture"], preferTun: false)
        for _ in 0..<200 where core.state == .starting { try await Task.sleep(for: .milliseconds(50)) }
        let started = core.state
        let detail = core.message
        await core.stop()
        #expect(started == .localProxy, Comment(rawValue: detail))
        #expect(core.state == .stopped)
        let sessions = try FileManager.default.contentsOfDirectory(atPath: root.path).filter { UUID(uuidString: $0) != nil }
        #expect(sessions.isEmpty)
    }

    @Test @MainActor func cancelledConcurrentStopsFinishStartupCleanup() async throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let core = try controller(root: root)
        for _ in 0..<3 {
            core.start(subscriptions: [subscription], selectedSubscriptionID: subscription.id, selectedNodeName: "Fixture", availableNodeNames: ["Fixture"], preferTun: false)
            await Task.yield()
            let first = Task { await core.stop() }
            first.cancel()
            let second = Task { await core.stop() }
            await first.value
            await second.value
            #expect(core.state == .stopped)
            #expect(core.processIdentifier == nil)
        }
        let sessions = (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []
        #expect(sessions.filter { UUID(uuidString: $0) != nil }.isEmpty)
    }

    @Test @MainActor func unexpectedExitCanRecoverAndReconnect() async throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let core = try controller(root: root)
        var losses = 0
        core.onLocalProxyFailure = { losses += 1 }
        core.start(subscriptions: [subscription], selectedSubscriptionID: subscription.id, selectedNodeName: "Fixture", availableNodeNames: ["Fixture"], preferTun: false)
        for _ in 0..<200 where core.state == .starting { try await Task.sleep(for: .milliseconds(50)) }
        guard core.state == .localProxy, let pid = core.processIdentifier else {
            Issue.record(Comment(rawValue: core.message))
            await core.stop()
            return
        }
        #expect(kill(pid, SIGKILL) == 0)
        for _ in 0..<200 where core.state != .failed { try await Task.sleep(for: .milliseconds(50)) }
        let failed = core.state
        let failure = core.message
        core.start(subscriptions: [subscription], selectedSubscriptionID: subscription.id, selectedNodeName: "Fixture", availableNodeNames: ["Fixture"], preferTun: false)
        for _ in 0..<200 where core.state == .starting { try await Task.sleep(for: .milliseconds(50)) }
        let reconnected = core.state
        await core.stop()
        #expect(failed == .failed)
        #expect(failure.contains("核心意外退出"))
        #expect(losses == 1)
        #expect(reconnected == .localProxy)
        #expect(core.state == .stopped, Comment(rawValue: core.message))
    }

    @MainActor private func controller(root: URL) throws -> MihomoController {
        try #require(FileManager.default.isExecutableFile(atPath: coreExecutable.path))
        // Preserve actual changes between enable and restore. A permanently
        // disabled stub looks like the user took ownership from this session.
        let network = SystemProxyManagerTests.FakeNetwork()
        let proxy = SystemProxyManager(transactionURL: root.appendingPathComponent("proxy.json"), runCommand: network.run)
        return MihomoController(systemProxy: proxy, executable: coreExecutable, runtimeRoot: root)
    }

    private func temporaryRoot() -> URL { FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString) }
    private var coreExecutable: URL {
        URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("Resources/mihomo")
    }
    private var subscription: MacSubscription {
        MacSubscription(id: UUID(uuidString: "CC7CC3A1-4484-4874-8824-0FF3BCC9BC44")!, name: "Fixture", source: "file://fixture",
                        payload: "proxies:\n  - name: 'Fixture'\n    type: socks5\n    server: 127.0.0.1\n    port: 9\n", nodeCount: 1, updatedAt: .distantPast)
    }
}
