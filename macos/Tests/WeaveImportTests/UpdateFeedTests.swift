import Foundation
import Testing
@testable import WeaveImport

@Test func versionsCompareByNumberThenPreRelease() {
    #expect(AppVersion("0.1.0-alpha9")! < AppVersion("0.1.0-alpha11")!)
    #expect(AppVersion("0.1.0-alpha11")! < AppVersion("0.1.0")!)
    #expect(AppVersion("0.9.0")! < AppVersion("0.10.0")!)
    #expect(AppVersion("1.0") == nil)
    #expect(AppVersion("1.0.x") == nil)
}

@Test func feedPicksTheNewestMacReleaseWithADigest() throws {
    func entry(_ tag: String, pre: Bool = false, name: String? = nil, digest: String = "sha256:" + String(repeating: "a", count: 64)) -> [String: Any] {
        let version = String(tag.split(separator: "v").last!)
        return ["tag_name": tag, "draft": false, "prerelease": pre,
                "assets": [["name": name ?? "Weave-macOS-\(version)-arm64.zip", "digest": digest, "size": 10]]]
    }
    let list = [entry("weave-next-v0.9.0"), entry("macos-v0.2.0"), entry("macos-v0.4.0", pre: true),
                entry("macos-v0.3.0", digest: "md5:x"), entry("macos-v0.2.5", name: "other.zip"), entry("macos-v0.1.0")]
    let found = try UpdateFeed.newest(in: JSONSerialization.data(withJSONObject: list), above: AppVersion("0.1.0")!)
    #expect(found?.version == "0.2.0")
    #expect(found?.url.absoluteString == "https://github.com/sundaysebasidian-byte/weave-client/releases/download/macos-v0.2.0/Weave-macOS-0.2.0-arm64.zip")
    #expect(try UpdateFeed.newest(in: JSONSerialization.data(withJSONObject: list), above: AppVersion("0.2.0")!) == nil)
}

private actor UpdateSourceProbe {
    private var calls: [URL] = []
    let metadata: UpdateFeed.Response
    let list: UpdateFeed.Response
    init(metadata: UpdateFeed.Response, list: UpdateFeed.Response) {
        self.metadata = metadata; self.list = list
    }
    func get(_ url: URL) -> UpdateFeed.Response {
        calls.append(url)
        return url == UpdateFeed.stableURL ? metadata : list
    }
    func requests() -> [URL] { calls }
}

private func stableFixture(version: String = "0.4.3", size: Int = 100, digest: String = String(repeating: "a", count: 64), schema: Int = 1) -> Data {
    try! JSONSerialization.data(withJSONObject: ["schema": schema, "version": version, "sha256": digest, "size": size,
       "url": "https://example.invalid/untrusted"])
}
private func listFixture() -> Data {
    try! JSONSerialization.data(withJSONObject: [["tag_name":"macos-v0.4.3","draft":false,"prerelease":false,
        "assets":[["name":"Weave-macOS-0.4.3-arm64.zip","size":100,"digest":"sha256:"+String(repeating:"b",count:64)]]]])
}

@Test func stableMetadataUsesOnlyCanonicalOriginalReleaseAndRejectsMalformedInputs() throws {
    let old = AppVersion("0.4.2")!
    let eligible = try UpdateFeed.stable(in: stableFixture(), above: old)
    let found = try #require(eligible)
    #expect(found.version == "0.4.3" && found.size == 100)
    #expect(found.url.absoluteString == "https://github.com/sundaysebasidian-byte/weave-client/releases/download/macos-v0.4.3/Weave-macOS-0.4.3-arm64.zip")
    #expect(found.page.absoluteString == "https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.4.3")
    #expect(try UpdateFeed.stable(in: stableFixture(version: "0.4.2"), above: old) == nil)
    for malformed in [stableFixture(version:"00.4.3"), stableFixture(version:"0.4.3-alpha2"),
                      stableFixture(size:0), stableFixture(size:UpdateFeed.maxPackageBytes+1),
                      stableFixture(digest:String(repeating:"g",count:64)), stableFixture(schema:2),
                      Data(repeating:0,count:UpdateFeed.maxStableBytes+1),
                      Data(#"{"schema":1,"version":"0.4.3","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","size":true}"#.utf8)] {
        #expect(throws: (any Error).self) { try UpdateFeed.stable(in: malformed, above: old) }
    }
}

@Test func stableSuccessAndAlreadyCurrentNeverSpendReleaseAPIQuota() async throws {
    let api = UpdateFeed.Response(data: Data(), status: 403, finalURL: UpdateFeed.releaseListURL)
    for current in [AppVersion("0.4.2")!, AppVersion("0.4.3")!] {
        let probe = UpdateSourceProbe(metadata: .init(data:stableFixture(),status:200,finalURL:UpdateFeed.stableURL),list:api)
        let result = try await UpdateFeed.latest(above:current, fetch:{ await probe.get($0) })
        #expect(result.source == .stable)
        #expect((result.release != nil) == (current < AppVersion("0.4.3")!))
        let actualRequests = await probe.requests()
        #expect(actualRequests == [UpdateFeed.stableURL])
    }
}

@Test func unavailableOrInvalidStaticMetadataFallsBackOnceToOriginalAPI() async throws {
    let api = UpdateFeed.Response(data:listFixture(),status:200,finalURL:UpdateFeed.releaseListURL)
    for bad in [UpdateFeed.Response(data:Data(),status:503,finalURL:UpdateFeed.stableURL),
                .init(data:stableFixture(),status:200,finalURL:URL(string:"https://example.invalid")),
                .init(data:stableFixture(schema:2),status:200,finalURL:UpdateFeed.stableURL)] {
        let probe = UpdateSourceProbe(metadata:bad,list:api)
        let found = try await UpdateFeed.latest(above:AppVersion("0.4.2")!,fetch:{ await probe.get($0) })
        #expect(found.source == .githubAPI && found.release?.sha256 == String(repeating:"b",count:64))
        let actualRequests = await probe.requests()
        #expect(actualRequests == [UpdateFeed.stableURL, UpdateFeed.releaseListURL])
    }
}

@Test func twoFailedFeedsDoNotClaimUpToDateOrRepeatRateLimitedRequest() async {
    let probe = UpdateSourceProbe(metadata:.init(data:Data(),status:404,finalURL:UpdateFeed.stableURL),
        list:.init(data:Data(),status:403,finalURL:UpdateFeed.releaseListURL))
    await #expect(throws: (any Error).self) {
        try await UpdateFeed.latest(above:AppVersion("0.4.2")!,fetch:{ await probe.get($0) })
    }
    let actualRequests = await probe.requests()
    #expect(actualRequests == [UpdateFeed.stableURL, UpdateFeed.releaseListURL])
}
