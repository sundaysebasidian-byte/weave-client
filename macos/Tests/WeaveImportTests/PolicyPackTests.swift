import Foundation
import Testing
@testable import WeaveImport

private let hash = "f0fd5aa8d67311cba92a32ce2165804516977464e9ba4590a4643868ca5073d6"
private let publicKey = "MCowBQYDK2VwAyEAjL/j9yytU6PLSVp7rTPYlAK23n/ITGBNYP91m+3L0Zo="
private let signature = "FmUw29umppIHR5L8JV8tIGRul5IUcnTzXO8T0VJkWHcj4bqH+uJphlgg8ho/V+yf/+NQgndkryERqDpuC0fHBg=="

private func document(version: Int = 1, sha: String = hash, signed: String = "", extra: String = "") -> String {
    """
    {"format":"weave-policy/v1","id":"privacy-core","name":"隐私基础","version":\(version),"description":"本地/规则",
     "rules":[{"type":"domain_suffix","value":"ads.example.com","action":"reject"},
              {"type":"PROCESS_NAME","value":"com.example.browser","action":"default"},
              {"type":"ip_cidr","value":"10.0.0.0/8","action":"direct"}],
     "sha256":"\(sha)"\(signed)\(extra)}
    """
}

/// The hash and the signature were made with openssl over the text Android writes.
@Test func aModuleKeepsAndroidsCanonicalText() throws {
    let pack = try PolicyPack.decode(document())
    #expect(pack.sha256 == hash)
    #expect(pack.fingerprint == nil)
    #expect(try PolicyPack.decode(pack.encoded()) == pack)
    #if canImport(Darwin)
    let signed = try PolicyPack.decode(document(
        signed: ",\"signature\":{\"algorithm\":\"Ed25519\",\"publicKey\":\"\(publicKey)\",\"value\":\"\(signature)\"}"))
    #expect(signed.fingerprint?.count == 64)
    #expect(try PolicyPack.decode(signed.encoded()) == signed)
    var forged = Data(base64Encoded: signature)!
    forged[0] ^= 1
    #expect(throws: ImportFailure.self) {
        try PolicyPack.decode(document(signed: ",\"signature\":{\"algorithm\":\"Ed25519\",\"publicKey\":\"\(publicKey)\",\"value\":\"\(forged.base64EncodedString())\"}"))
    }
    #endif
}

@Test(arguments: [
    document(sha: String(repeating: "0", count: 64)), document(extra: ",\"other\":1"), document(extra: ",\"version\":2"),
    document(extra: ",\"signature\":null"), document(version: 0), document() + "x", "{}", "[]", "not json",
    document().replacingOccurrences(of: "ads.example.com", with: "ads.example.com,DIRECT"),
    document().replacingOccurrences(of: "\"version\":1", with: "\"version\":1.0"),
    document().replacingOccurrences(of: "\"action\":\"reject\"", with: "\"action\":\"proxy\""),
])
func brokenModulesAreRefused(_ text: String) {
    #expect(throws: (any Error).self) { try PolicyPack.decode(text) }
}

@Test func updatesNeedANewerVersionFromTheSamePublisher() throws {
    var old = try PolicyPack.decode(document())
    var next = old
    #expect(throws: ImportFailure.self) { try PolicyPack.Review(previous: old, next: next) }
    next.version = 2
    next.rules = [old.rules[0], .init(type: .domain, value: "new.example.com", action: .reject)]
    let review = try PolicyPack.Review(previous: old, next: next)
    #expect(review.added == [next.rules[1]])
    #expect(review.removed == [old.rules[1], old.rules[2]])
    #expect(review.capabilities.first { $0.type == .domain }?.after == 1)
    old.signature = .init(algorithm: "Ed25519", publicKey: publicKey, value: signature)
    #expect(throws: ImportFailure.self) { try PolicyPack.Review(previous: old, next: next) }
}

@Test func onlyActiveModulesContributeAndRepeatsCollapse() throws {
    var first = try PolicyPack.decode(document())
    first.active = true
    var second = first
    second.id = "a"
    second.rules = [first.rules[2], first.rules[0]]
    #expect(PolicyPack.activeRules([first, second]) == [first.rules[2], first.rules[0], first.rules[1]])
    first.active = false
    #expect(PolicyPack.activeRules([first]).isEmpty)
}
