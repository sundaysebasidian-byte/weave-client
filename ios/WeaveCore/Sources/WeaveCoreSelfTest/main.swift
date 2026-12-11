import Foundation
import WeaveCore

enum SelfTestFailure: Error {
    case failed(String)
}

@main
struct WeaveCoreSelfTest {
    static func main() async throws {
        try testNodeParser()
        try testURIConversion()
        try testURLPolicy()
        try testTransferCodec()
        try await testLANTransfer()
        try await testLANExportEnds()
        try await testLANExportCannotStartAfterCancellation()
        try await testLANExportRejectsNonLANHost()
        try await testSecureStore()
        try await testVaultPreservesBytesAfterRejectedRead()
        try await testTruncatedVaultCannotBeReplaced()
        try await testVaultRetriesAfterReadFailure()
        try testRuntimeCompiler()
        print("WeaveCoreSelfTest: 13 checks passed")
    }

    private static func require(_ condition: @autoclosure () -> Bool, _ message: String) throws {
        guard condition() else { throw SelfTestFailure.failed(message) }
    }

    private static func testNodeParser() throws {
        let payload = """
        proxies:
          - name: '🇯🇵 JP-N1 (0.3x)'
            type: vless
          - { name: "DE-N1 (0.3x)", type: trojan, server: example.com, port: 443 }
        proxy-groups: []
        """
        try require(
            ClashNodeParser.parse(payload) == ["🇯🇵 JP-N1 (0.3x)", "DE-N1 (0.3x)"],
            "node parser"
        )
        try require(
            ClashNodeParser.displayName("🇯🇵 JP-N1 (0.3x)") == "JP-N1 (0.3x)",
            "node display name"
        )
    }

    private static func testURIConversion() throws {
        let input = """
        vless://00000000-0000-0000-0000-000000000001@example.com:443?security=tls&sni=example.com#JP-N1
        trojan://secret@example.net:443?security=tls#US-N1
        """
        let payload = try SubscriptionImporter.normalizeForMihomo(input)
        try require(payload.contains("type: vless"), "vless conversion")
        try require(payload.contains("type: trojan"), "trojan conversion")
        try require(ClashNodeParser.parse(payload) == ["JP-N1", "US-N1"], "converted nodes")
    }

    private static func testURLPolicy() throws {
        do {
            _ = try SubscriptionImporter.validateRemoteURL("https://192.168.1.1/sub")
            throw SelfTestFailure.failed("private URL accepted")
        } catch is WeaveError {}
        do {
            _ = try SubscriptionImporter.validateRemoteURL("http://example.com/sub")
            throw SelfTestFailure.failed("plain HTTP accepted")
        } catch is WeaveError {}
        let publicURL = try SubscriptionImporter.validateRemoteURL("https://example.com/sub")
        try require(publicURL.host == "example.com", "public HTTPS URL rejected")
    }

    private static func testTransferCodec() throws {
        let items = [TransferSubscription(name: "演示", source: "https://example.com", payload: "proxies: []")]
        let key = Data(repeating: 7, count: 32)
        let packet = try TransferCodec.seal(TransferCodec.encode(items), key: key)
        let decoded = try TransferCodec.decode(TransferCodec.open(packet, key: key))
        try require(decoded == items, "transfer round trip")
        var tampered = packet
        tampered[tampered.index(before: tampered.endIndex)] ^= 0x01
        do {
            _ = try TransferCodec.open(tampered, key: key)
            throw SelfTestFailure.failed("tampered transfer accepted")
        } catch let error as SelfTestFailure { throw error }
        catch {}
    }

    private static func testLANTransfer() async throws {
        let payload = "proxies: []\n# " + String(repeating: "示", count: 350_000)
        let items = [TransferSubscription(name: "演示", source: "https://example.com", payload: payload)]
        let material = try TransferMaterial.make(items: items)
        let server = OneTimeTransferServer(packet: material.packet, token: material.token)
        defer { server.stop() }
        let port = try await server.start(host: "127.0.0.1", expirySeconds: 10)
        let link = TransferLink(host: "127.0.0.1", port: port, token: material.token, key: material.key)
        let staleToken = (material.token.first == "0" ? "1" : "0") + String(material.token.dropFirst())
        let staleLink = TransferLink(host: link.host, port: port, token: staleToken, key: material.key)
        do {
            _ = try await LANTransferClient.fetch(staleLink)
            throw SelfTestFailure.failed("stale link accepted")
        } catch WeaveError.message(let message) {
            try require(message == "发送设备拒绝了传输或链接已失效", "stale link returned an unexpected error")
        }
        try require(server.canShare, "rejection invalidated the active share")
        let packet = try await LANTransferClient.fetch(TransferLink.parse(link.string))
        let received = try TransferCodec.decode(TransferCodec.open(packet, key: link.key))
        try require(received == items, "LAN share did not return the original subscription")
        let end = try await exportEnd(server)
        try require(end == .used && !server.canShare, "a read share remained available")
        print("LAN export: stale link rejected and encrypted subscription received once")
    }

    private static func testLANExportEnds() async throws {
        let expiring = OneTimeTransferServer(packet: Data(), token: "fixture")
        defer { expiring.stop() }
        _ = try await expiring.start(host: "127.0.0.1", expirySeconds: 0.2)
        let expiration = try await exportEnd(expiring)
        try require(expiration == .expired && !expiring.canShare, "expired share did not close")

        let stopped = OneTimeTransferServer(packet: Data(), token: "fixture")
        defer { stopped.stop() }
        _ = try await stopped.start(host: "127.0.0.1")
        try require(stopped.canShare, "replacement share did not start")
        stopped.stop()
        let stop = try await exportEnd(stopped)
        try require(stop == .stopped && !stopped.canShare, "manually stopped share did not close")
        print("LAN export: expiry and manual stop close their respective shares")
    }

    private static func testLANExportCannotStartAfterCancellation() async throws {
        let server = OneTimeTransferServer(packet: Data(), token: "fixture")
        defer { server.stop() }
        let startup = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await server.start(host: "127.0.0.1")
        }
        do {
            _ = try await startup.value
            throw SelfTestFailure.failed("cancelled startup published a port")
        } catch is CancellationError {}
        let end = try await exportEnd(server)
        try require(end == .stopped && !server.canShare, "cancelled startup left a live share")
        print("LAN export: cancelled startup leaves no live share")
    }

    private static func testLANExportRejectsNonLANHost() async throws {
        let server = OneTimeTransferServer(packet: Data(), token: "fixture")
        defer { server.stop() }
        do {
            _ = try await server.start(host: "192.0.2.1")
            throw SelfTestFailure.failed("non-LAN interface started sharing")
        } catch is WeaveError {}
        try require(!server.canShare, "invalid interface left a live share")
        print("LAN export: non-LAN interface rejected before starting")
    }

    private static func exportEnd(_ server: OneTimeTransferServer) async throws -> OneTimeTransferServer.End {
        try await withThrowingTaskGroup(of: OneTimeTransferServer.End.self) { group in
            group.addTask {
                for await end in server.completion { return end }
                throw SelfTestFailure.failed("no share outcome")
            }
            group.addTask {
                try await Task.sleep(for: .seconds(3))
                throw SelfTestFailure.failed("share did not finish in time")
            }
            defer { group.cancelAll() }
            guard let result = try await group.next() else { throw SelfTestFailure.failed("no share outcome") }
            return result
        }
    }

    private static func testSecureStore() async throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("weave-ios-store-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let key = Data(repeating: 9, count: 32)
        let payload = """
        proxies:
          - name: secret-node
            type: trojan
            server: example.com
            port: 443
            password: top-secret
        """
        let store = try SecureSubscriptionStore(directory: directory, keyData: key)
        _ = try await store.importPayload(
            ImportedSubscriptionPayload(suggestedName: "private", source: "https://example.com", payload: payload)
        )
        let encrypted = try Data(contentsOf: directory.appendingPathComponent("subscriptions.enc"))
        try require(!String(decoding: encrypted, as: UTF8.self).contains("top-secret"), "plaintext vault")
        let reopened = try SecureSubscriptionStore(directory: directory, keyData: key)
        let reopenedItems = try await reopened.all()
        try require(reopenedItems.first?.name == "private", "vault persistence")
    }

    private static func testVaultPreservesBytesAfterRejectedRead() async throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("weave-ios-unreadable-\(UUID())", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let key = Data(repeating: 9, count: 32)
        let owner = try SecureSubscriptionStore(directory: directory, keyData: key)
        try await owner.replaceAll(with: [transferFixture("original")])
        let file = directory.appendingPathComponent("subscriptions.enc")
        let encrypted = try Data(contentsOf: file)
        let wrongKeyStore = try SecureSubscriptionStore(directory: directory, keyData: Data(repeating: 7, count: 32))
        do {
            _ = try await wrongKeyStore.all()
            throw SelfTestFailure.failed("vault opened with the wrong key")
        } catch is WeaveError {}
        do {
            try await wrongKeyStore.replaceAll(with: [transferFixture("incoming")])
            throw SelfTestFailure.failed("LAN import overwrote the vault after a rejected read")
        } catch is WeaveError {}
        let preserved = try Data(contentsOf: file)
        try require(preserved == encrypted, "rejected writes changed the encrypted vault")
        let reopenedOwner = try SecureSubscriptionStore(directory: directory, keyData: key)
        let reopened = try await reopenedOwner.all()
        try require(reopened.map(\.name) == ["original"], "the original key could no longer recover the vault")
        print("Vault: a rejected load never opens the store for writes")
    }

    private static func testTruncatedVaultCannotBeReplaced() async throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("weave-ios-truncated-\(UUID())", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = try SecureSubscriptionStore(directory: directory, keyData: Data(repeating: 9, count: 32))
        let file = directory.appendingPathComponent("subscriptions.enc")
        try Data().write(to: file)
        do {
            try await store.replaceAll(with: [transferFixture("incoming")])
            throw SelfTestFailure.failed("an empty existing vault was treated as a new installation")
        } catch is WeaveError {}
        let preserved = try Data(contentsOf: file)
        try require(preserved.isEmpty, "the truncated vault was overwritten")
        print("Vault: an existing zero-byte file is rejected")
    }

    private static func testVaultRetriesAfterReadFailure() async throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("weave-ios-recovery-\(UUID())", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let key = Data(repeating: 9, count: 32)
        let writer = try SecureSubscriptionStore(directory: directory, keyData: key)
        try await writer.replaceAll(with: [transferFixture("original")])
        let originals = try await writer.all()
        let file = directory.appendingPathComponent("subscriptions.enc")
        let encrypted = try Data(contentsOf: file)
        try Data(encrypted.prefix(1)).write(to: file)
        let store = try SecureSubscriptionStore(directory: directory, keyData: key)
        do {
            _ = try await store.all()
            throw SelfTestFailure.failed("unreadable vault was accepted")
        } catch is WeaveError {}
        try encrypted.write(to: file, options: .atomic)
        try await store.replaceAll(with: [transferFixture("incoming")])
        let reopened = try SecureSubscriptionStore(directory: directory, keyData: key)
        let merged = try await reopened.all()
        try require(merged.map(\.name) == ["original", "incoming"], "retry lost previously encrypted subscriptions")
        try require(merged.first?.id == originals.first?.id, "retry changed the original subscription's identity")
        print("Vault: a later successful read preserves the existing records on import")
    }

    private static func transferFixture(_ name: String) -> TransferSubscription {
        TransferSubscription(
            name: name,
            source: "https://example.com/sub",
            payload: "proxies:\n  - { name: Fixture, type: trojan, server: example.com, port: 443, password: synthetic }"
        )
    }

    private static func testRuntimeCompiler() throws {
        let subscription = WeaveSubscription(
            name: "main",
            source: "https://example.com",
            payload: """
            proxies:
              - name: JP-N1
                type: trojan
                server: example.com
                port: 443
                password: secret
            """,
            nodeCount: 1
        )
        let yaml = try RuntimeConfigCompiler.compileYAML(
            subscriptions: [subscription],
            selection: RuntimeSelection(subscriptionID: subscription.id, nodeName: "JP-N1"),
            routes: [DomainRouteRule(domainSuffix: "youtube.com", target: .direct)],
            preferences: RuntimePreferences()
        )
        guard let domain = yaml.range(of: "DOMAIN-SUFFIX,youtube.com,DIRECT"),
              let fallback = yaml.range(of: "MATCH,weave.") else {
            throw SelfTestFailure.failed("runtime rules missing")
        }
        try require(domain.lowerBound < fallback.lowerBound, "runtime rule priority")
        do {
            _ = try RuntimeConfigCompiler.compileYAML(
                subscriptions: [subscription],
                selection: RuntimeSelection(subscriptionID: subscription.id),
                routes: [DomainRouteRule(domainSuffix: "example.com,REJECT", target: .direct)],
                preferences: RuntimePreferences()
            )
            throw SelfTestFailure.failed("runtime domain rule injection accepted")
        } catch let error as SelfTestFailure { throw error }
        catch is WeaveError {}
        do {
            _ = try RuntimeConfigCompiler.compileYAML(
                subscriptions: [subscription],
                selection: RuntimeSelection(subscriptionID: subscription.id),
                routes: [],
                preferences: RuntimePreferences(
                    dnsProfile: .custom,
                    customDNSEndpoint: "https://user@example.com/dns-query?token=secret"
                )
            )
            throw SelfTestFailure.failed("unsafe custom DNS accepted")
        } catch let error as SelfTestFailure { throw error }
        catch is WeaveError {}

        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("weave-ios-runtime-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let descriptor = try RuntimeConfigCompiler.stage(
            in: directory,
            subscriptions: [subscription],
            selection: RuntimeSelection(subscriptionID: subscription.id),
            routes: [],
            preferences: RuntimePreferences(ipv6Mode: .ipv4Only)
        )
        try require(descriptor.schemaVersion == 2, "runtime descriptor schema")
        try require(!descriptor.ipv6Enabled, "runtime IPv6 handoff")
        let runtime = try RuntimeConfigCompiler.validateStagedRuntime(
            descriptor: descriptor,
            in: directory
        )
        if let binary = ProcessInfo.processInfo.environment["WEAVE_MIHOMO_BINARY"] {
            let process = Process()
            let output = Pipe()
            process.executableURL = URL(fileURLWithPath: binary)
            process.arguments = [
                "-t", "-d", runtime.path,
                "-f", runtime.appendingPathComponent("config.yaml").path,
            ]
            process.standardOutput = output
            process.standardError = output
            try process.run()
            process.waitUntilExit()
            let detail = String(decoding: output.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
            guard process.terminationStatus == 0 else {
                throw SelfTestFailure.failed("mihomo config validation: \(detail)")
            }
        }
    }
}
