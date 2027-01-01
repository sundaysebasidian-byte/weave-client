import Foundation

/// The same category lists Android ships (app/src/main/assets/services/catalog.txt).
struct ServiceCatalog: Sendable {
    struct Category: Sendable {
        var domains: [String] = []
        var networks: [String] = []
    }

    var date = ""
    var categories: [ServiceKind: Category] = [:]

    init?(text: String) {
        var lines = text.split(whereSeparator: \.isNewline)[...]
        guard lines.popFirst() == "weave-services 1" else { return nil }
        var current: (kind: ServiceKind, networks: Bool)?
        for line in lines {
            if line.hasPrefix("date ") {
                date = String(line.dropFirst(5))
            } else if line.hasPrefix("@") {
                let parts = line.dropFirst().split(separator: "/", maxSplits: 1)
                current = parts.first.flatMap { ServiceKind(rawValue: String($0)) }.map { ($0, parts.count == 2) }
            } else if let current {
                if current.networks { categories[current.kind, default: Category()].networks.append(String(line)) }
                else { categories[current.kind, default: Category()].domains.append(String(line)) }
            }
        }
        if categories.isEmpty { return nil }
    }

    /// Read when a plan is built and then let go: it is needed for a moment, not for the whole session.
    static var bundled: ServiceCatalog? {
        WeaveResources.url("services/catalog.txt")
            .flatMap { try? String(contentsOf: $0, encoding: .utf8) }
            .flatMap(ServiceCatalog.init(text:))
    }
}

/// Domain lists behind the built-in policies, made by tools/build-mac-policy-lists.py.
struct PolicyLists: Sendable {
    var ads: [String] = []
    var adult: [String] = []
    /// Mainland sites the core's own category leaves out.
    var mainland: [String] = []

    init?(text: String) {
        var lines = text.split(whereSeparator: \.isNewline)[...]
        guard lines.popFirst() == "weave-policies 1" else { return nil }
        var section: WritableKeyPath<PolicyLists, [String]>?
        for line in lines where !line.hasPrefix("date ") {
            switch line {
            case "@ads": section = \.ads
            case "@adult": section = \.adult
            case "@cn": section = \.mainland
            default:
                guard let section else { return nil }
                self[keyPath: section].append(String(line))
            }
        }
        if ads.isEmpty || adult.isEmpty || mainland.isEmpty { return nil }
    }

    /// Read when a plan is built and then let go: it is needed for a moment, not for the whole session.
    static var bundled: PolicyLists? {
        WeaveResources.url("policies/lists.txt")
            .flatMap { try? String(contentsOf: $0, encoding: .utf8) }
            .flatMap(PolicyLists.init(text:))
    }
}

/// Data shipped beside the app. `WEAVE_ASSETS_DIR` points `swift run` and tests at the repository copies, separated by colons.
enum WeaveResources {
    static func url(_ path: String) -> URL? {
        let folders = ProcessInfo.processInfo.environment["WEAVE_ASSETS_DIR"]?.split(separator: ":") ?? []
        let roots = [Bundle.main.resourceURL].compactMap { $0 } + folders.map { URL(fileURLWithPath: String($0), isDirectory: true) }
        return roots.map { $0.appendingPathComponent(path) }
            .first { FileManager.default.fileExists(atPath: $0.path) }
    }

    static var geodata: URL? { url("geodata") }
}
