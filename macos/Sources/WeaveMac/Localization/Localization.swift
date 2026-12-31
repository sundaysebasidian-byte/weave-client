import Foundation

/// Android's languages. Chinese source strings are the keys, as on Android.
enum WeaveLanguage: String, CaseIterable, Identifiable {
    case zhHans = "zh-CN"
    case zhHant = "zh-TW"
    case en, ja, fr, de, ko, ru, es, ar, hi

    var id: String { rawValue }

    var nativeName: String {
        switch self {
        case .zhHans: "简体中文"
        case .zhHant: "繁體中文"
        case .en: "English"
        case .ja: "日本語"
        case .fr: "Français"
        case .de: "Deutsch"
        case .ko: "한국어"
        case .ru: "Русский"
        case .es: "Español"
        case .ar: "العربية"
        case .hi: "हिन्दी"
        }
    }

    /// The best match for the system's preferred languages; English when none fits.
    static func system(_ preferred: [String]) -> WeaveLanguage {
        for tag in preferred {
            let lower = tag.lowercased()
            if lower.hasPrefix("zh") {
                return lower.contains("hant") || lower.contains("-tw") || lower.contains("-hk") ? .zhHant : .zhHans
            }
            if let match = allCases.first(where: { lower.hasPrefix($0.rawValue) }) { return match }
        }
        return .en
    }
}

enum Localization {
    /// Read by `L`; the root view rebuilds when it changes.
    nonisolated(unsafe) static var current = WeaveLanguage.zhHans

    /// The column order of `translations`.
    static let columns: [WeaveLanguage] = [.zhHant, .en, .ja, .fr, .de, .ko, .ru, .es, .ar, .hi]

    static let table: [String: [String]] = {
        var result: [String: [String]] = [:]
        for line in translations.split(separator: "\n") {
            let fields = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
            if fields.count == columns.count + 1 { result[fields[0]] = Array(fields.dropFirst()) }
        }
        return result
    }()

    /// Copy without a translation, such as a message with details from the system, is shown as written.
    static func translate(_ key: String, to language: WeaveLanguage) -> String {
        guard language != .zhHans, let column = columns.firstIndex(of: language) else { return key }
        if let row = table[key] { return row[column] }
        // A message with a value after a colon, such as one naming the rejected entry.
        if let colon = key.firstIndex(of: "："), let row = table[String(key[...colon]) + "%@"] {
            return row[column].replacingOccurrences(of: "%@", with: String(key[key.index(after: colon)...]))
        }
        return key
    }
}

func L(_ key: String) -> String { Localization.translate(key, to: Localization.current) }

/// `%@` placeholders are filled in order.
func L(_ key: String, _ arguments: CustomStringConvertible...) -> String {
    L(key, arguments: arguments)
}

func L(_ key: String, arguments: [CustomStringConvertible]) -> String {
    var parts = L(key).components(separatedBy: "%@")
    var result = parts.removeFirst()
    for (index, part) in parts.enumerated() {
        result += (index < arguments.count ? arguments[index].description : "") + part
    }
    return result
}
