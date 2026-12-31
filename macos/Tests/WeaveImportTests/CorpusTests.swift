import Foundation
import Testing
@testable import WeaveImport

/// The Android app's conversion corpus (SubscriptionCorpus.kt), so both platforms read the same
/// input into the same node. Clash YAML cases belong to the app's YAML reader.
@Suite struct CorpusTests {
    static func cases() throws -> [Fields] {
        let url = try #require(Bundle.module.url(forResource: "corpus", withExtension: "json", subdirectory: "Fixtures"))
        let root = try RelaxedJSON.document(String(contentsOf: url, encoding: .utf8))
        return try #require(root.items).compactMap(\.fields)
    }

    private static let formats: [String: NodeImport.Format] = [
        "URI_LIST": .links, "SING_BOX_JSON": .singBox, "V2RAY_JSON": .xray, "SIP008_JSON": .sip008,
        "WIREGUARD_CONF": .wireGuard, "OPENVPN_CONF": .openVPN,
    ]

    private static func matches(_ actual: NodeValue?, _ expected: NodeValue) -> Bool {
        switch expected {
        case .null: actual == nil
        case let .map(fields): actual?.fields.map { found in fields.pairs.allSatisfy { matches(found[$0.0], $0.1) } } == true
        default: actual == expected
        }
    }

    @Test func everyCaseKeepsItsSettings() throws {
        var problems: [String] = []
        var checked = 0
        for item in try Self.cases() {
            let title = item["title"]?.string ?? "?"
            guard let format = Self.formats[item["format"]?.string ?? ""] else { continue }
            checked += 1
            do {
                let result = try #require(try NodeImport.read(item["input"]?.string ?? ""), "\(title)")
                if result.format != format { problems.append("\(title): read as \(result.format)") }
                if !result.skipped.isEmpty { problems.append("\(title): skipped \(result.skipped)") }
                guard result.converted.nodes.count == 1 else {
                    problems.append("\(title): \(result.converted.nodes.count) nodes")
                    continue
                }
                let node = result.converted.nodes[0]
                for (path, expected) in item["fields"]?.fields?.pairs ?? [] {
                    let actual = path.split(separator: ".").reduce(NodeValue.map(node) as NodeValue?) { $0?.fields?[String($1)] }
                    if !Self.matches(actual, expected) {
                        problems.append("\(title): \(path) is \(actual?.json ?? "nil") instead of \(expected.json)")
                    }
                }
                // The written document must read back unchanged.
                #expect(try RelaxedJSON.object(NodeValue.map(node).json) == node, "\(title)")
            } catch {
                problems.append("\(title): \(error)")
            }
        }
        #expect(checked > 80)
        #expect(problems.isEmpty, "\(problems.joined(separator: "\n"))")
    }

    @Test func oneBadLineDoesNotCostTheOthers() throws {
        let plugin = "ss://\(Data("aes-128-gcm:pw".utf8).base64EncodedString())@edge.example:443?plugin=unknown#plugin"
        let result = try #require(try NodeImport.read("""
        STATUS=1 GB / 100 GB
        # comment
        // another comment
        trojan://pw@edge.example:443#good
        future://edge.example:443#future
        trojan://edge.example:443#no%20password
        vless://00000000-0000-4000-8000-000000000001@edge.example:443?type=quic#quic
        anytls://pw@edge.example:443?security=reality&pbk=x#reality
        \(plugin)
        a line with a secret
        vmess://%%%
        """))
        #expect(result.converted.nodes.compactMap { $0.text("name") } == ["good"])
        #expect(result.skipped.map(\.name) == ["future", "no password", "quic", "reality", "plugin", nil, "vmess"])
        #expect(result.skipped.map(\.reason) == [.unknownProtocol, .incomplete, .option, .option, .option, .malformed, .malformed])
    }

    @Test func aSubscriptionWithoutUsableNodesSaysWhy() {
        #expect(throws: ImportFailure.self) { try NodeImport.read("trojan://edge.example:443#one") }
        do { _ = try NodeImport.read("trojan://edge.example:443#one") }
        catch { #expect(error.localizedDescription == "one 缺少密码") }
    }

    @Test func repeatedNamesAreNumberedAndLinksOnOneLineSplit() throws {
        let result = try #require(try NodeImport.read("trojan://pw@a.example:443#n trojan://pw@b.example:443#n\r\ntrojan://pw@c.example:443#a b"))
        #expect(result.converted.nodes.compactMap { $0.text("name") } == ["n", "n (2)", "a b"])
    }

    @Test func otherTextIsNotClaimed() throws {
        #expect(try NodeImport.read("proxies:\n  - {name: n, type: ss}") == nil)
        #expect(try NodeImport.read("https://example.com/subscribe") == nil)
        #expect(NodeImport.isWebPage("<!DOCTYPE html><html></html>"))
        #expect(NodeImport.unwrap(Data("trojan://pw@edge.example:443#good".utf8).base64EncodedString()) == "trojan://pw@edge.example:443#good")
    }

    @Test func punycodeHosts() {
        #expect(Punycode.host("例子.example") == "xn--fsqu00a.example")
        #expect(Punycode.host("bücher.de") == "xn--bcher-kva.de")
    }
}
