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
    public static let stableURL = URL(string: "https://sundaysebasidian-byte.github.io/weave-client/macos-stable.json")!
    public static let releaseListURL = URL(string: "https://api.github.com/repos/\(repository)/releases?per_page=50")!
    public static let maxStableBytes = 4096
    public static let maxListBytes = 4 * 1024 * 1024

    public enum Source: String, Sendable, Equatable { case stable, githubAPI }
    public struct Lookup: Sendable {
        public let release: Release?
        public let source: Source
    }
    public struct Response: Sendable {
        public let data: Data
        public let status: Int
        public let finalURL: URL?
        public init(data: Data, status: Int, finalURL: URL?) {
            self.data = data; self.status = status; self.finalURL = finalURL
        }
    }
    private struct Stable: Decodable {
        let schema: Int
        let version: String
        let size: Int
        let sha256: String
    }

    public struct Release: Equatable, Sendable {
        public let version: String
        public let url: URL
        public let sha256: String
        public let size: Int
        public let page: URL
    }

    public static func assetName(_ version: String) -> String { "Weave-macOS-\(version)-arm64.zip" }

    /// The static publication pointer is bounded metadata, not authority to
    /// bypass package trust. Canonical URLs are rebuilt locally; the updater
    /// still checks the exact byte count, SHA-256, version and original signer.
    public static func stable(in data: Data, above current: AppVersion) throws -> Release? {
        guard !data.isEmpty, data.count <= maxStableBytes else {
            throw ImportFailure("更新列表格式无效")
        }
        let entry = try JSONDecoder().decode(Stable.self, from: data)
        let digest = entry.sha256.lowercased()
        guard entry.schema == 1, let version = AppVersion(entry.version),
              version.pre.isEmpty, version.description == entry.version,
              entry.size > 0, entry.size <= maxPackageBytes,
              digest.utf8.count == 64,
              digest.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else {
            throw ImportFailure("更新列表格式无效")
        }
        guard version > current else { return nil }
        let tag = tagPrefix + entry.version
        let name = assetName(entry.version)
        let url = URL(string: "https://github.com/\(repository)/releases/download/\(tag)/\(name)")!
        let page = URL(string: "https://github.com/\(repository)/releases/tag/\(tag)")!
        return Release(version: entry.version, url: url, sha256: digest, size: entry.size, page: page)
    }

    /// The regular public static pointer is authoritative, even if it names
    /// the installed version. If it is unavailable or invalid, retain the
    /// original public release-list path. No tokens, retries or alternate hosts.
    public static func latest(above current: AppVersion) async throws -> Lookup {
        try await latest(above: current, fetch: { url in
            var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
            request.setValue(url == stableURL ? "application/json" : "application/vnd.github+json", forHTTPHeaderField: "Accept")
            request.setValue("Weave-Update", forHTTPHeaderField: "User-Agent")
            // The shared session keeps its cache databases open for the life of the process.
            let session = URLSession(configuration: .ephemeral)
            defer { session.finishTasksAndInvalidate() }
            let (data, response) = try await session.data(for: request)
            return Response(data: data, status: (response as? HTTPURLResponse)?.statusCode ?? 0, finalURL: response.url)
        })
    }

    public static func latest(above current: AppVersion,
                              fetch: @Sendable (URL) async throws -> Response) async throws -> Lookup {
        do {
            let response = try await fetch(stableURL)
            try Task.checkCancellation()
            guard response.status == 200, response.finalURL == stableURL else {
                throw ImportFailure("暂时无法读取更新列表，请稍后再试")
            }
            return Lookup(release: try stable(in: response.data, above: current), source: .stable)
        } catch {
            try Task.checkCancellation()
        }
        let response = try await fetch(releaseListURL)
        try Task.checkCancellation()
        guard response.status == 200, response.data.count <= maxListBytes else {
            throw ImportFailure("暂时无法读取更新列表，请稍后再试")
        }
        return Lookup(release: try newest(in: response.data, above: current), source: .githubAPI)
    }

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
