import WeaveCoreRuntime
import Foundation
import Testing
@testable import WeaveMac

@Suite("Subscription import semantics")
struct SubscriptionImportTests {
    private let vless = "vless://12345678-1234-1234-1234-123456789abc@example.invalid:443"

    private func converted(_ text: String) throws -> String {
        try DirectSubscriptionImporter.inlinePayload(from: text).payload
    }

    private func contains(_ payload: String, _ values: [String]) {
        for value in values { #expect(payload.contains(value), Comment(rawValue: "\(value) missing in \(payload)")) }
    }

    @Test func transportAndTLSOptionsSurviveTheWholeImport() throws {
        contains(try converted(vless + "?type=grpc&serviceName=my-service&security=tls#GRPC"), ["grpc-service-name", "my-service"])
        contains(try converted(vless + "?type=tcp&security=reality&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=aabb&flow=xtls-rprx-vision&fp=chrome&sni=example.invalid#Reality"),
                 ["reality-opts", "public-key", "short-id", "xtls-rprx-vision", "client-fingerprint", "chrome"])
        contains(try converted("trojan://secret@example.invalid:443?type=ws&path=%2Fws&host=cdn.invalid&sni=tls.invalid#Trojan"), ["ws-opts", "/ws", "cdn.invalid"])
        contains(try converted("hy2://secret@example.invalid:443?obfs=salamander&obfs-password=obfuscation#HY2"), ["obfs-password", "obfuscation"])
    }

    @Test func oneUnreadableEntryIsReportedAndTheRestKept() throws {
        let imported = try DirectSubscriptionImporter.inlinePayload(
            from: "socks5://user:pass@example.invalid:1080#Good\nunsupported://user@example.invalid:443#Bad")
        #expect(ClashNodeNames.parse(imported.payload) == ["Good"])
        #expect(imported.skipped.count == 1)
    }

    @Test func base64HasSameSemantics() throws {
        let uri = vless + "?type=grpc&serviceName=base64-service&security=tls#GRPC"
        #expect(try converted(Data(uri.utf8).base64EncodedString()) == converted(uri))
    }

    @Test func clashNodesTheCoreWouldRefuseAreSetAside() throws {
        let input = """
        proxies:
        - {name: good, type: socks5, server: example.invalid, port: 1080}
        - {name: files, type: wireguard, server: example.invalid, port: 1, private-key: /etc/key}
        - {name: odd, type: nonsense, server: example.invalid, port: 1}
        - {name: chained, type: socks5, server: example.invalid, port: 1080, dialer-proxy: odd}
        - {name: through, type: socks5, server: example.invalid, port: 1080, dialer-proxy: good}
        """
        let imported = try DirectSubscriptionImporter.inlinePayload(from: input)
        #expect(ClashNodeNames.parse(imported.payload) == ["good", "through"])
        #expect(Set(imported.skipped.map(\.name)) == ["files", "odd", "chained"])
    }

    @Test func aFilteredRelayStaysWhileAnOfferedNodeDialsThroughIt() throws {
        var subscription = MacSubscription(id: UUID(), name: "Test", source: "local", payload: """
        proxies:
        - {name: relay, type: socks5, server: example.invalid, port: 1080}
        - {name: exit, type: socks5, server: example.invalid, port: 1081, dialer-proxy: relay}
        - {name: other, type: socks5, server: example.invalid, port: 1082}
        """, nodeCount: 3, updatedAt: Date())
        var options = SubscriptionOptions()
        options.hidden = ["relay", "other"]
        subscription.options = options
        #expect(ClashNodeNames.parse(try SubscriptionNodes.effective(subscription).payload) == ["relay", "exit"])
    }

    @Test func hiddenSecondaryProviderCannotResurfaceInAConnection() throws {
        let active = MacSubscription(id: UUID(), name: "Test", source: "local", payload: """
        proxies:
        - {name: exit, type: socks5, server: example.invalid, port: 1081}
        """, nodeCount: 1, updatedAt: Date())
        var other = MacSubscription(id: UUID(), name: "Other", source: "local", payload: active.payload,
                                    nodeCount: 1, updatedAt: Date())
        var options = SubscriptionOptions()
        options.hidden = ["exit"]
        other.options = options
        let values = [active, other]
        #expect(try SubscriptionNodes.forConnection(values, selected: active.id) == [active])
        #expect(throws: (any Error).self) { try SubscriptionNodes.forConnection(values, selected: other.id) }
    }

    @Test func webPagesAndEmptyContentAreRefused() {
        for text in ["<!DOCTYPE html><html><body>login</body></html>", "", "proxies: []"] {
            #expect(throws: (any Error).self) { try converted(text) }
        }
    }

    @Test func decodedVmessControlCharactersCannotInjectYAML() throws {
        let object = ["add": "example.invalid", "port": "443", "id": "12345678-1234-1234-1234-123456789abc", "ps": "first\n  external-controller: bad"]
        let data = try JSONSerialization.data(withJSONObject: object)
        let imported = try? DirectSubscriptionImporter.inlinePayload(from: "vmess://" + data.base64EncodedString())
        #expect(imported?.payload.split(separator: "\n").contains { $0.hasPrefix("external-controller") || $0.hasPrefix("  external-controller") } != true)
    }

    @Test func supportedProtocolFixturesAreAcceptedByActualCore() throws {
        let vmess = #"{"add":"example.invalid","port":443,"id":"12345678-1234-1234-1234-123456789abc","aid":0,"net":"grpc","path":"grpc-service","tls":"tls","scy":"auto","ps":"VMess"}"#
        let uris = [
            "ss://aes-128-gcm:fixture@example.invalid:443#SS",
            "socks5://user:fixture@example.invalid:1080#SOCKS",
            "trojan://fixture@example.invalid:443?type=ws&path=%2Fws&host=cdn.invalid&sni=tls.invalid#Trojan",
            vless + "?type=grpc&serviceName=service&security=tls#VLESS",
            vless + "?type=tcp&security=reality&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=aabb&flow=xtls-rprx-vision&fp=chrome&sni=example.invalid#Reality",
            "hy2://fixture@example.invalid:443?obfs=salamander&obfs-password=obfuscation#Hysteria",
            "tuic://12345678-1234-1234-1234-123456789abc:fixture@example.invalid:443?congestion_control=bbr&udp_relay_mode=native&alpn=h3#TUIC",
            "vmess://" + Data(vmess.utf8).base64EncodedString(),
            "anytls://fixture@example.invalid:443?sni=example.invalid#AnyTLS",
            "wireguard://AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA%3D@example.invalid:443?publickey=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA%3D&address=10.0.0.2%2F32#WireGuard",
        ]
        let converted = try DirectSubscriptionImporter.inlinePayload(from: uris.joined(separator: "\n"))
        let names = try ClashProviderDocument(converted.payload).names
        #expect(names.count == uris.count)
        let selected = MacSubscription(id: UUID(), name: "Protocol fixtures", source: "file://fixture", payload: converted.payload, nodeCount: names.count, updatedAt: .distantPast)
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let runtime = try CoreRuntime.prepare(provider: selected.payload, selectedNodeName: nil, enableTun: false, root: root)
        defer { _ = try? runtime.directory.removeAfterCoreExit() }
        let executable = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("Resources/mihomo")
        _ = try BoundedCommand.run(executable: executable.path,
                                  arguments: ["-t", "-d", runtime.directory.url.path, "-f", runtime.directory.url.appendingPathComponent("config.yaml").path], timeout: 10)
    }

    @Test func nodesTheCoreRefusesDoNotBlockTheOthers() throws {
        let input = """
        proxies:
        - {name: first, type: socks5, server: example.invalid, port: 1}
        - {name: cipher, type: ss, server: example.invalid, port: 1, cipher: unheard-of, password: x}
        - {name: middle, type: ss, server: example.invalid, port: 1, cipher: aes-128-gcm, password: x}
        - {name: key, type: vless, server: example.invalid, port: 1, uuid: x, tls: true, reality-opts: {public-key: short}}
        - {name: behind, type: socks5, server: example.invalid, port: 1, dialer-proxy: cipher}
        - {name: last, type: sudoku, server: example.invalid, port: 1, key: fixture}
        """
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let executable = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("Resources/mihomo")
        let checked = try CoreNodeCheck.screen(try converted(input), executable: executable, root: root)
        #expect(checked.refused == ["cipher", "key", "behind"])
        #expect(ClashNodeNames.parse(checked.payload) == ["first", "middle", "last"])
        #expect(try FileManager.default.contentsOfDirectory(atPath: root.path).isEmpty)
    }

    @Test func unindentedYAMLSequenceRetainsEveryNodeAndRemovesControls() throws {
        let input = "proxies:\n- {name: first, type: socks5, server: example.invalid, port: 1080}\n- name: second\n  type: socks5\n  server: example.invalid\n  port: 1080\nexternal-controller: 0.0.0.0:9090\n"
        let clean = try ClashProviderSanitizer.sanitize(input)
        #expect(ClashNodeNames.parse(clean) == ["first", "second"])
        #expect(!clean.contains("external-controller"))
    }
}
