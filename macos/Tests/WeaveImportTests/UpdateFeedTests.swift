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
