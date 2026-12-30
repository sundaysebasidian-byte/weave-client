/// A two-letter region code for the exit, read from the node name (Android's domain/ExitMonogram.kt).
/// Flag emoji win, then well-known region names; anything else has none rather than a guess.
enum ExitMonogram {
    static func of(_ name: String) -> String? {
        var previous: UInt32 = 0
        for scalar in name.unicodeScalars {
            let value = scalar.value
            if flags.contains(previous), flags.contains(value) {
                return String([previous, value].compactMap { Unicode.Scalar($0 - flags.lowerBound + 65).map { Character($0) } })
            }
            previous = value
        }
        let lower = Array(name.lowercased())
        return regions.first { $0.words.contains { contains(lower, Array($0)) } }?.code
    }

    private static let flags: ClosedRange<UInt32> = 0x1F1E6...0x1F1FF

    /// Latin keywords match whole words only, so "usa" never matches inside "jerusalem".
    private static func contains(_ text: [Character], _ word: [Character]) -> Bool {
        guard word.count <= text.count else { return false }
        let latin = word[0].isASCII
        func letter(_ index: Int) -> Bool { text.indices.contains(index) && ("a"..."z").contains(text[index]) }
        return (0...(text.count - word.count)).contains { start in
            text[start..<start + word.count].elementsEqual(word) && (!latin || !letter(start - 1) && !letter(start + word.count))
        }
    }

    private static let regions: [(code: String, words: [String])] = [
        ("HK", ["香港", "hong kong", "hongkong"]),
        ("TW", ["台湾", "臺灣", "台灣", "taiwan"]),
        ("JP", ["日本", "japan", "tokyo", "东京", "osaka", "大阪"]),
        ("SG", ["新加坡", "singapore"]),
        ("US", ["美国", "美國", "united states", "usa", "los angeles", "洛杉矶", "san jose", "seattle"]),
        ("KR", ["韩国", "韓國", "korea", "首尔", "seoul"]),
        ("GB", ["英国", "英國", "united kingdom", "london", "伦敦"]),
        ("DE", ["德国", "德國", "germany", "frankfurt", "法兰克福"]),
        ("FR", ["法国", "法國", "france", "paris"]),
        ("NL", ["荷兰", "荷蘭", "netherlands", "amsterdam"]),
        ("CA", ["加拿大", "canada"]),
        ("AU", ["澳大利亚", "澳洲", "australia", "sydney"]),
        // Before India: the Chinese name of Indonesia starts with that of India.
        ("ID", ["印度尼西亚", "印度尼西亞", "印尼", "雅加达", "雅加達", "indonesia", "jakarta"]),
        ("IN", ["印度", "india"]),
        ("MO", ["澳门", "澳門", "macau", "macao"]),
    ]
}
