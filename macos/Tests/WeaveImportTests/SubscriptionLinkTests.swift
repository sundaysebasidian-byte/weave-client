import Foundation
import Testing
@testable import WeaveImport

/// The same cases as Android's ExternalImportParserTest.
@Suite("Links that carry a subscription address")
struct SubscriptionLinkTests {
    @Test(arguments: [
        ("https://example.invalid/sub?token=fixture%2Bvalue#Home+Desk", "https://example.invalid/sub?token=fixture%2Bvalue", "Home+Desk"),
        ("HTTPS://example.invalid/sub", "HTTPS://example.invalid/sub", nil),
        ("hiddify://import/https://example.invalid/profile?url=monthly&name=plan+one#Desk", "https://example.invalid/profile?url=monthly&name=plan+one", "Desk"),
        ("WEAVE://IMPORT/https://example.invalid/p", "https://example.invalid/p", nil),
        ("weave://import/https%3A%2F%2Fexample.invalid%2Fp%3Fa%3D1?name=Desk", "https://example.invalid/p?a=1", "Desk"),
        ("clash://install-config?url=https%3A%2F%2Fexample.com%2Fsub%3Ftoken%3Dabc&name=My%20Sub", "https://example.com/sub?token=abc", "My Sub"),
        ("clash://install-config?url=https%3A%2F%2Fexample.com%2Fp%3Flabel%3D%2523keep%23Home%2BDesk", "https://example.com/p?label=%23keep", "Home+Desk"),
        ("clash://install-config?url=https://example.com/sub?token=abc&flag=clash&name=Mine", "https://example.com/sub?token=abc&flag=clash", "Mine"),
        ("clash-verge://install-config?url=https%3A%2F%2Fexample.com%2Fsub", "https://example.com/sub", nil),
        ("sing-box://import-remote-profile?url=https%3A%2F%2Fprovider.example%2Fp#Work", "https://provider.example/p", "Work"),
        ("sub://aHR0cHM6Ly9leGFtcGxlLmNvbS9zdWI", "https://example.com/sub", nil),
        ("http://example.com/sub?token=1", "https://example.com/sub?token=1", nil),
        ("https://example.com/sub?target=clash&url=a|b 香", "https://example.com/sub?target=clash&url=a%7Cb%20%E9%A6%99", nil),
    ])
    func addressAndNameAreFound(text: String, url: String, name: String?) {
        let link = SubscriptionLink.parse(text)
        #expect(link?.url == url)
        #expect(link?.name == name)
    }

    @Test(arguments: [
        "weave://lan/v1/token?host=1.2.3.4&port=1#key", "weave://lan/v1/fixture?url=https%3A%2F%2Fexample.invalid%2Fdemo",
        "weave://not-import/https://example.invalid/p", "javascript:alert(1)", "vless://uuid@host.example:443?type=tcp#node",
        "http://user:password@example.com:8080#node", "http://example.com:8080", "clash://install-config?url=http%3A%2F%2Fexample.com%2Fsub",
        "proxies: []", "", "https://a.example/1\nhttps://a.example/2",
    ])
    func otherTextIsLeftToTheOtherReaders(text: String) {
        #expect(SubscriptionLink.parse(text) == nil)
    }

    @Test func namesLoseControlsAndDirectionOverrides() {
        let prefix = "weave://import?url=https%3A%2F%2Fexample.invalid%2Fsub&name="
        #expect(SubscriptionLink.parse(prefix + "safe%E2%80%AEtxt.exe%E2%80%AC")?.name == "safetxt.exe")
        #expect(SubscriptionLink.parse(prefix + "%0Abad%09name" + String(repeating: "x", count: 200))?.name?.count == 80)
    }

    @Test func wallessIsAskedForEveryNode() {
        #expect(SubscriptionLink.adapted("https://a.walless.top/x") == "https://a.walless.top/x?cluster=false")
        #expect(SubscriptionLink.adapted("https://walless.top/x?a=1") == "https://walless.top/x?a=1&cluster=false")
        #expect(SubscriptionLink.adapted("https://walless.top/x?cluster=true") == "https://walless.top/x?cluster=true")
        #expect(SubscriptionLink.adapted("https://notwalless.top/x") == "https://notwalless.top/x")
    }
}

@Suite("Node collection rules")
struct ProviderRulesTests {
    private func rules(_ json: String) throws -> ProviderRules {
        try ProviderRules(try #require(RelaxedJSON.document(json).fields))
    }

    @Test func filtersPickAndOrder() throws {
        let rules = try rules(#"{"filter":"JP`HK","exclude-filter":"x2","exclude-type":"ss|http"}"#)
        let picked = rules.select([("HK 1", "vmess"), ("JP 1", "vmess"), ("HK x2", "vmess"), ("JP 2", "ss"), ("US", "vmess")])
        #expect(picked.map(\.name) == ["JP 1", "HK 1"])
    }

    @Test func renamingFollowsTheCore() throws {
        let rules = try rules(#"{"override":{"proxy-name":[{"pattern":"(\\w+)-(\\d)","target":"${2} $1 $$5"}],"additional-prefix":"[","additional-suffix":"]"}}"#)
        #expect(rules.select([("HK-1", "ss")]).map(\.name) == ["[1 HK $5]"])
    }

    @Test(arguments: [#"{"filter":"("}"#, #"{"override":{"override-expr":"x"}}"#])
    func whatCannotBeFollowedIsRefused(json: String) {
        #expect(throws: (any Error).self) { try rules(json) }
    }
}
