import Foundation

/// The local choices about which of a subscription's nodes are used, as on Android.
public enum NodeFilter {
    public static let maxWords = 24
    public static let maxWordLength = 48

    /// Words separated by commas or new lines; nil when there are too many or one is too long.
    public static func words(_ text: String) -> [String]? {
        var seen = Set<String>()
        let words = text.split(whereSeparator: { $0 == "," || $0 == "，" || $0.isNewline })
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty && seen.insert($0.lowercased()).inserted }
        guard words.count <= maxWords, words.allSatisfy({ $0.count <= maxWordLength }) else { return nil }
        return words
    }

    public static func hides(_ name: String, words: [String]) -> Bool {
        words.contains { name.range(of: $0, options: .caseInsensitive) != nil }
    }

    /// The traffic multiplier a label states, such as `x2` or `0.5倍`; nil when it states none or two.
    // NSRegularExpression is immutable and documented thread-safe. Compile
    // this constant grammar once, only on the first relevant label.
    private static let multiplierExpression: NSRegularExpression? = {
        let number = #"([0-9]{1,5}(?:\.[0-9]{1,4})?)"#
        let pattern = "(?<![A-Za-z0-9.])(?:\(number)\\s*[xX×倍]|[xX×]\\s*\(number))(?![A-Za-z0-9.])"
        return try? NSRegularExpression(pattern: pattern)
    }()

    public static func multiplier(_ name: String) -> Double? {
        // An ASCII word or a decimal fragment beside the number is usually a model or a version.
        guard name.contains(where: { "xX×倍".contains($0) }),
              let expression = multiplierExpression else { return nil }
        var value: Double?
        for match in expression.matches(in: name, range: NSRange(name.startIndex..., in: name)) {
            let range = match.range(at: 1).location != NSNotFound ? match.range(at: 1) : match.range(at: 2)
            guard let text = Range(range, in: name), let next = Double(name[text]), next > 0,
                  value == nil || value == next else { return nil }
            value = next
        }
        return value
    }
}

/// The `subscription-userinfo` and `profile-update-interval` response headers.
public struct SubscriptionUsage: Codable, Hashable, Sendable {
    public var upload: Int64
    public var download: Int64
    public var total: Int64
    /// Seconds since 1970; nil when the provider states no expiry.
    public var expire: Int64?

    public var used: Int64 {
        let (sum, overflow) = upload.addingReportingOverflow(download)
        return overflow ? .max : sum
    }

    public init?(header: String) {
        guard header.utf8.count <= 512 else { return nil }
        var values: [String: Int64] = [:]
        for field in header.split(whereSeparator: { $0 == ";" || $0 == "," }) {
            let parts = field.split(separator: "=", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespaces) }
            guard parts.count == 2, let number = Double(parts[1]), number.isFinite, number >= 0 else { continue }
            values[parts[0].lowercased()] = number >= 9.2e18 ? .max : Int64(number)
        }
        guard values["upload"] != nil || values["download"] != nil || values["total"] != nil || values["expire"] != nil else { return nil }
        upload = values["upload"] ?? 0
        download = values["download"] ?? 0
        total = values["total"] ?? 0
        expire = values["expire"].flatMap { $0 > 0 && $0 < 100_000_000_000 ? $0 : nil }
    }

    /// Whole hours between 1 and 30 days.
    public static func updateHours(header: String) -> Int? {
        Int(header.trimmingCharacters(in: .whitespaces)).flatMap { (1...720).contains($0) ? $0 : nil }
    }
}
