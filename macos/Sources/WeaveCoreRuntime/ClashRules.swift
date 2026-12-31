import Foundation
import WeaveCoreBroker
import Yams

/// The routing rules of a Clash configuration, reduced to what a Weave rule can express.
public struct ClashRules: Sendable {
    public enum Target: Sendable, Equatable { case direct, reject, proxy }

    public struct Rule: Sendable, Equatable {
        /// A `LocalRule.Kind` raw value.
        public var kind: String
        public var value: String
        public var target: Target
    }

    public struct Provider: Sendable, Equatable {
        public var name: String
        public var url: String
        public var behavior: String
        public var target: Target
    }

    public private(set) var rules: [Rule] = []
    public private(set) var providers: [Provider] = []
    public private(set) var skipped = 0

    private static let kinds = [
        "DOMAIN": "domain", "DOMAIN-SUFFIX": "suffix", "DOMAIN-KEYWORD": "keyword",
        "IP-CIDR": "cidr", "IP-CIDR6": "cidr", "DST-PORT": "port", "NETWORK": "network",
        "PROCESS-NAME": "process", "GEOSITE": "geosite", "GEOIP": "geoip",
    ]

    public init(_ text: String) throws {
        guard text.utf8.count <= 5 * 1024 * 1024 else { throw WeaveMacError.message("订阅内容超过 5 MiB 限制") }
        let root = try? Yams.load(yaml: text) as? [String: Any]
        let lines: [String]
        if let listed = root?["rules"] as? [Any] {
            lines = listed.compactMap { $0 as? String }
        } else {
            // A bare list of rule lines, as people paste them.
            lines = text.split(whereSeparator: \.isNewline).map {
                var line = $0.trimmingCharacters(in: .whitespaces)
                if line.hasPrefix("- ") { line = String(line.dropFirst(2)) }
                return line.trimmingCharacters(in: CharacterSet(charactersIn: "'\""))
            }.filter { $0.contains(",") && !$0.hasPrefix("#") }
        }
        let declared = root?["rule-providers"] as? [String: Any] ?? [:]
        for line in lines.prefix(20_000) {
            let parts = line.split(separator: ",", omittingEmptySubsequences: false)
                .map { $0.trimmingCharacters(in: .whitespaces) }
            let type = parts.first?.uppercased() ?? ""
            // The default exit already takes what nothing else matched.
            if type == "MATCH" || type == "FINAL" { continue }
            guard parts.count >= 3, !parts[1].isEmpty else {
                skipped += 1
                continue
            }
            let target = Self.target(parts[2])
            if type == "RULE-SET" {
                guard let provider = declared[parts[1]] as? [String: Any], let url = provider["url"] as? String,
                      url.lowercased().hasPrefix("https://"), let behavior = provider["behavior"] as? String,
                      (provider["format"] as? String)?.lowercased() != "mrs" else {
                    skipped += 1
                    continue
                }
                providers.append(.init(name: String(parts[1].prefix(80)), url: url,
                                       behavior: behavior.lowercased(), target: target))
            } else if let kind = Self.kinds[type] {
                rules.append(.init(kind: kind, value: parts[1], target: target))
            } else {
                skipped += 1
            }
        }
        skipped += max(0, lines.count - 20_000)
        guard !rules.isEmpty || !providers.isEmpty else { throw WeaveMacError.message("没有找到可以导入的分流规则") }
    }

    private static func target(_ name: String) -> Target {
        let upper = name.uppercased()
        if upper == "DIRECT" { return .direct }
        if upper.hasPrefix("REJECT") { return .reject }
        return .proxy
    }
}
