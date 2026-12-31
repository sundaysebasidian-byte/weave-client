import Foundation
import Testing
import WeaveImport
@testable import WeaveCoreRuntime

@Suite("Reading subscriptions other clients accept")
struct SubscriptionContentTests {
    private func read(_ text: String) throws -> SubscriptionContent.Nodes { try SubscriptionContent(text).nodes() }

    @Test func oneIncompleteOrRepeatedNodeDoesNotCostTheSubscription() throws {
        let nodes = try read("""
        port: 7890
        proxies:
        - {name: same, type: socks5, server: a.example.com, port: 1}
        - {name: same, type: socks5, server: b.example.com, port: 2}
        - {type: socks5, server: c.example.com, port: 3}
        - {name: 2024, type: SOCKS5, server: d.example.com, port: 4}
        - {name: "tab\\there", type: socks5, server: e.example.com, port: 5}
        - {name: later, type: brand-new, server: f.example.com, port: 6}
        - DOMAIN-SUFFIX,example.com,DIRECT
        """)
        #expect(nodes.names == ["same", "same (2)", "2024", "tab here"])
        #expect(nodes.skipped.map(\.reason) == [.incomplete, .unknownProtocol])
        // What was stored is read again under the strict rules.
        #expect(try ClashProviderDocument(nodes.payload).names == nodes.names)
        #expect(nodes.payload.contains("type: socks5"))
        #expect(!nodes.payload.contains("7890"))
    }

    @Test func emojiMadeOfSeveralScalarsStayWhole() throws {
        let names = ["👨‍👩‍👧 Home", "🏴󠁧󠁢󠁥󠁮󠁧󠁿 England", "🇭🇰 香港 01", "0123"]
        let text = "proxies:\n" + names.map { "- {name: '\($0)', type: socks5, server: example.com, port: 1}" }.joined(separator: "\n")
        let nodes = try read(text)
        #expect(nodes.names == names)
        #expect(try ClashProviderDocument(ClashProviderDocument(nodes.payload).sanitized()).names == names)
    }

    @Test func taggedNumbersStayText() throws {
        let nodes = try read("proxies: [{name: a, type: ss, server: example.com, port: 1, cipher: aes-128-gcm, password: !<str> 0123456}]")
        #expect(nodes.payload.contains("\"0123456\""))
        #expect(!nodes.payload.contains("!<"))
    }

    @Test func optionsTheCoreIgnoresAreDropped() throws {
        let nodes = try read("""
        proxies:
        - name: vmess
          type: vmess
          server: example.com
          port: 443
          uuid: 12345678-1234-1234-1234-123456789abc
          interface-name: en0
          routing-mark: 6666
          some-vendor-note: hello
          servername:
          skip_cert_verify: true
          alpn: h2
          network: ws
          ws-opts: {path: /a, headers: {Host: [cdn.example.com]}, made-up: 1}
        - {name: trojan, type: trojan, server: example.com, port: 443, password: x, tls: false, sni: ''}
        - {name: ss, type: ss, server: example.com, port: 1, cipher: aes-128-gcm, password: x, plugin: '', plugin-opts: {mode: tls}}
        """)
        #expect(nodes.names == ["vmess", "trojan", "ss"])
        #expect(nodes.skipped.isEmpty)
        for gone in ["interface-name", "routing-mark", "vendor", "made-up", "servername", "skip_cert", "plugin", "tls: false"] {
            #expect(!nodes.payload.contains(gone), Comment(rawValue: gone))
        }
        for kept in ["skip-cert-verify: true", "alterId: 0", "cipher: auto", "- h2", "Host: cdn.example.com"] {
            #expect(nodes.payload.contains(kept), Comment(rawValue: kept))
        }
    }

    @Test func filesOnThisMacAreNeverNamed() throws {
        let text = """
        proxies:
        - {name: ok, type: socks5, server: example.com, port: 1}
        - {name: cert, type: trojan, server: example.com, port: 1, password: x, certificate: /etc/passwd, private-key: /etc/key}
        - {name: ssh, type: ssh, server: example.com, port: 22, username: x, private-key: /Users/me/.ssh/id}
        proxy-providers:
          disk: {type: file, path: /etc/passwd}
        """
        let nodes = try read(text)
        #expect(nodes.names == ["ok"])
        #expect(Set(nodes.skipped.compactMap(\.name)) == ["cert", "ssh", "disk"])
        #expect(!nodes.payload.contains("/etc"))
    }

    @Test func collectionsAreFilteredRenamedAndMerged() throws {
        let content = try SubscriptionContent("""
        proxies: [{name: own, type: socks5, server: example.com, port: 1}]
        proxy-providers:
          far:
            type: http
            url: ./nodes?token=a
            header: {User-Agent: [clash], Authorization: secret}
            filter: 'HK|SG'
            override: {additional-prefix: '[far] ', udp: true, proxy-name: [{pattern: 'HK-(\\d+)', target: '香港 $1'}]}
          near: {type: inline, payload: [{name: own, type: socks5, server: example.com, port: 1}, {name: other, type: socks5, server: example.com, port: 9}]}
        """)
        let far = try #require(content.collections.first)
        #expect(content.collections.count == 1)
        #expect(far.address == "./nodes?token=a")
        #expect(far.headers == ["User-Agent": ["clash"], "Authorization": ["secret"]])
        let links = Data("socks5://u:p@example.com:2#HK-01\nsocks5://u:p@example.com:3#US-01\nsocks5://u:p@example.com:4#SG-01".utf8)
        let nodes = try content.nodes([far: .text(links.base64EncodedString())])
        #expect(nodes.names == ["own", "[far] 香港 01", "[far] SG-01", "other"])
        #expect(nodes.missing.isEmpty)
        let without = try content.nodes([far: .failed])
        #expect(without.names == ["own", "other"])
        #expect(without.missing == ["far"])
    }

    @Test func nestedCollectionsAreNotFollowed() throws {
        let content = try SubscriptionContent("proxy-providers: {a: {type: http, url: 'https://example.com/a'}}")
        let child = "proxy-providers: {b: {type: http, url: 'https://example.com/b'}}"
        #expect(throws: (any Error).self) { try content.nodes([content.collections[0]: .text(child)]) }
    }

    @Test func aCaptionIsNotAConfiguration() throws {
        #expect(!SubscriptionContent.hasNodeSection("proxies: nearby servers\nsocks5://u:p@example.com:1#a"))
        #expect(SubscriptionContent.hasNodeSection("a: 1\r\n\"proxies\": &p\r\n- {}"))
        #expect(SubscriptionContent.hasNodeSection("x: &x []\nproxies: *x"))
        #expect(throws: WeaveMacError.self) { try read("Your subscription has expired") }
    }

    @Test func refusedNodeIsReadFromTheCoreOutput() {
        #expect(CoreNodeCheck.refusedIndex("level=error msg=\"proxy 12: ss example.com:1 initialize error\"") == 12)
        #expect(CoreNodeCheck.refusedIndex("configuration test is successful") == nil)
    }
}
