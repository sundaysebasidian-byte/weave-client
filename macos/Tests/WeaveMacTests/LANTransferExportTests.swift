import Combine
import CryptoKit
import Foundation
import Testing
import WeaveCoreRuntime
@testable import WeaveMac

@Suite("LAN transfer export presentation", .serialized, .timeLimit(.minutes(1))) @MainActor
struct LANTransferExportTests {
    @Test func expiredShareClearsItsLinkAndConfirmationCode() async throws {
        let fixture = try await Fixture()
        let model = fixture.model
        defer { fixture.close() }

        // Listener expiry starts on a Network queue, not on the MainActor.
        // The failed hosted test lasted eleven seconds with a two-second polling limit.
        // Keep a realistic live window in this positive presentation fixture;
        // the zero-lifetime negative below separately exercises early expiry.
        var shown: TransferLink?
        let watch = model.$exportLink.sink { if let link = $0 { shown = link } }
        defer { watch.cancel() }
        model.startExport(host: "127.0.0.1", expirySeconds: 20)
        let published = try await waitUntil(timeout: .seconds(25)) { shown != nil }
        try #require(published)
        let link = try #require(shown)
        #expect(link.confirmationCode.count == 6)

        let cleared = try await waitUntil(timeout: .seconds(25)) {
            model.exportLink == nil && model.exportMessage.contains("已过期")
        }
        #expect(cleared, "An expired share must disappear from the export card")
        #expect(model.exportMessage.contains("已过期"))
    }

    @Test func anExpiredListenerCannotOfferAnUnpublishedLink() async throws {
        // Real loopback listener and actual completion stream; no injected clock.
        let server = OneTimeTransferServer(packet: Data([1, 2, 3]), token: String(repeating: "0", count: 32))
        defer { server.stop() }
        _ = try await server.start(host: "127.0.0.1", expirySeconds: 0)
        var events = server.completion.makeAsyncIterator()
        let end = await events.next()
        if case .expired? = end {} else { Issue.record("Expected listener expiry") }
        // This is the same gate used before AppModel publishes the link.
        #expect(!server.canShare)
    }

    @Test func actualReceiverConsumesTheShareAndClosesItsExportCard() async throws {
        let fixture = try await Fixture()
        let model = fixture.model
        defer { fixture.close() }

        model.startExport(host: "127.0.0.1", expirySeconds: 30)
        let published = try await waitUntil(timeout: .seconds(25)) { model.exportLink != nil }
        try #require(published)
        let link = try #require(model.exportLink)
        let packet = try await LANTransferClient.fetch(link, timeout: .seconds(3))
        let records = try TransferCodec.decode(TransferCodec.open(packet, key: link.key))
        #expect(records.map(\.name) == ["Demo"])

        let cleared = try await waitUntil { model.exportLink == nil }
        #expect(cleared)
        #expect(model.exportMessage.contains("已使用"))
        await #expect(throws: (any Error).self) { try await LANTransferClient.fetch(link, timeout: .seconds(1)) }
    }

    @Test func endingTheOldShareKeepsItsReplacementAvailable() async throws {
        let fixture = try await Fixture()
        let model = fixture.model
        defer { fixture.close() }

        model.startExport(host: "127.0.0.1", expirySeconds: 20)
        let published = try await waitUntil(timeout: .seconds(25)) { model.exportLink != nil }
        try #require(published)
        let original = try #require(model.exportLink)
        model.stopExport()
        #expect(model.exportLink == nil)
        #expect(model.exportMessage.contains("已停止"))

        model.startExport(host: "127.0.0.1", expirySeconds: 30)
        let replaced = try await waitUntil(timeout: .seconds(25)) { model.exportLink != nil }
        try #require(replaced)
        let replacement = try #require(model.exportLink)
        #expect(replacement != original)
        try await Task.sleep(for: .milliseconds(650))
        #expect(model.exportLink == replacement)
        #expect(model.exportMessage.contains("等待接收"))
    }

    @Test func cancellingStartupDoesNotPublishALinkAndAllowsRetry() async throws {
        let fixture = try await Fixture()
        let model = fixture.model
        defer { fixture.close() }

        model.startExport(host: "127.0.0.1", expirySeconds: 30)
        model.stopExport()
        let stopped = try await waitUntil { !model.transferBusy }
        #expect(stopped)
        #expect(model.exportLink == nil)
        #expect(model.exportMessage.contains("已停止"))

        model.startExport(host: "127.0.0.1", expirySeconds: 30)
        let published = try await waitUntil { model.exportLink != nil }
        #expect(published)
    }

    @Test func failedStartupLeavesTheExportCardReadyToRetry() async throws {
        let fixture = try await Fixture()
        let model = fixture.model
        defer { fixture.close() }

        model.startExport(host: "invalid-address")
        let finished = try await waitUntil { !model.transferBusy }
        #expect(finished)
        #expect(model.exportLink == nil)
        #expect(model.exportMessage.contains("局域网 IPv4 地址"))
    }

    private func waitUntil(timeout: Duration = .seconds(25), _ condition: () -> Bool) async throws -> Bool {
        let deadline = ContinuousClock.now + timeout
        while !condition(), ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(10))
        }
        return condition()
    }

    @MainActor private struct Fixture {
        let directory: URL
        let defaultsName: String
        let defaults: UserDefaults
        let model: AppModel

        init() async throws {
            let directory = FileManager.default.temporaryDirectory.appendingPathComponent("weave-export-\(UUID())")
            let defaultsName = "WeaveExportTests.\(UUID())"
            let defaults = try #require(UserDefaults(suiteName: defaultsName))
            let vault = SubscriptionVault(directory: directory, keyStore: Key())
            try await vault.importTransfer([TransferSubscription(name: "Demo", source: "file://fixture",
                payload: "proxies: [{name: Demo, type: socks5, server: 192.0.2.1, port: 1080}]")])
            let proxy = SystemProxyManager(transactionURL: directory.appendingPathComponent("proxy.json"), runCommand: { _, _ in
                throw WeaveMacError.message("The export test does not use the system proxy")
            })
            self.directory = directory
            self.defaultsName = defaultsName
            self.defaults = defaults
            self.model = AppModel(vault: vault, core: MihomoController(systemProxy: proxy), defaults: defaults)
        }

        func close() {
            model.stopExport()
            defaults.removePersistentDomain(forName: defaultsName)
            try? FileManager.default.removeItem(at: directory)
        }
    }

    private struct Key: SubscriptionKeyStore {
        let key = SymmetricKey(size: .bits256)
        func loadKey(createIfMissing: Bool) throws -> SymmetricKey { key }
    }
}
