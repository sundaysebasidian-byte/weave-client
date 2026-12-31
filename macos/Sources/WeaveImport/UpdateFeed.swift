import Foundation

/// A version such as `0.2.0` or `0.1.0-alpha11`; a pre-release sorts before its release.
public struct AppVersion: Comparable, Sendable, CustomStringConvertible {
    public let numbers: [Int]
    public let pre: String

    public init?(_ text: String) {
        let parts = text.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
        let numbers = parts[0].split(separator: ".", omittingEmptySubsequences: false).map { part -> Int? in
            part.count <= 6 && part.allSatisfy({ ("0"..."9").contains($0) }) ? Int(part) : nil
        }
        guard numbers.count == 3, numbers.allSatisfy({ $0 != nil }) else { return nil }
        self.numbers = numbers.map { $0! }
        pre = parts.count > 1 ? String(parts[1]) : ""
    }

    public var description: String { numbers.map(String.init).joined(separator: ".") + (pre.isEmpty ? "" : "-\(pre)") }

    public static func < (left: AppVersion, right: AppVersion) -> Bool {
        if left.numbers != right.numbers { return left.numbers.lexicographicallyPrecedes(right.numbers) }
        if left.pre.isEmpty || right.pre.isEmpty { return !left.pre.isEmpty && right.pre.isEmpty }
        return left.pre.compare(right.pre, options: .numeric) == .orderedAscending
    }
}

/// The macOS releases in the repository's GitHub release list.
public enum UpdateFeed {
    public static let tagPrefix = "macos-v"
    public static let repository = "sundaysebasidian-byte/weave-client"
    public static let maxPackageBytes = 300 * 1024 * 1024

    public struct Release: Equatable, Sendable {
        public let version: String
        public let url: URL
        public let sha256: String
        public let size: Int
        public let page: URL
    }

    public static func assetName(_ version: String) -> String { "Weave-macOS-\(version)-arm64.zip" }

    /// The newest release above `current`, ignoring drafts, pre-releases and anything not shaped as expected.
    public static func newest(in data: Data, above current: AppVersion) throws -> Release? {
        guard let list = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
            throw ImportFailure("更新列表格式无效")
        }
        var best: (AppVersion, Release)?
        for entry in list {
            guard let tag = entry["tag_name"] as? String, tag.hasPrefix(tagPrefix),
                  entry["draft"] as? Bool == false, entry["prerelease"] as? Bool == false,
                  let version = AppVersion(String(tag.dropFirst(tagPrefix.count))), version.pre.isEmpty, tag == tagPrefix + version.description, version > current,
                  best.map({ version > $0.0 }) ?? true,
                  let assets = entry["assets"] as? [[String: Any]] else { continue }
            let name = assetName(version.description)
            // The address is built here, so the list cannot point the download elsewhere.
            guard let url = URL(string: "https://github.com/\(repository)/releases/download/\(tag)/\(name)"),
                  let page = URL(string: "https://github.com/\(repository)/releases/tag/\(tag)"),
                  let asset = assets.first(where: { $0["name"] as? String == name }),
                  let digest = asset["digest"] as? String, digest.hasPrefix("sha256:"),
                  let size = asset["size"] as? Int, size > 0, size <= maxPackageBytes else { continue }
            let hex = String(digest.dropFirst(7)).lowercased()
            guard hex.count == 64, hex.utf8.count == 64, hex.allSatisfy(\.isHexDigit) else { continue }
            best = (version, Release(version: version.description, url: url, sha256: hex, size: size, page: page))
        }
        return best?.1
    }
}
