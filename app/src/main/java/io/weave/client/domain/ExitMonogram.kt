package io.weave.client.domain

/**
 * A two-letter region code for the exit monogram on Home, read from the node name the user's
 * subscription provides. Flag emoji win, then well-known region names; anything else has no
 * monogram and Home shows a route glyph instead of guessing. The keywords are matching data, not
 * UI copy.
 */
object ExitMonogram {
    fun of(name: String): String? {
        var previous = -1
        var offset = 0
        while (offset < name.length) {
            val point = Character.codePointAt(name, offset)
            if (previous in REGIONAL_A..REGIONAL_Z && point in REGIONAL_A..REGIONAL_Z) {
                return "${'A' + (previous - REGIONAL_A)}${'A' + (point - REGIONAL_A)}"
            }
            previous = point
            offset += Character.charCount(point)
        }
        val lower = name.lowercase().replace('_', ' ').replace('-', ' ')
        // Common early regions keep the original priority-first string searches.
        for (priority in 0 until EARLY_REGIONS) {
            val region = regions[priority]
            if (region.second.any { containsKeyword(lower, it) }) return region.first
        }
        val lookup = keywordIndex
        var best = regions.size
        for (start in lower.indices) {
            val first = lower[start]
            val candidates = if (first.code < lookup.ascii.size) lookup.ascii[first.code]
                else {
                    val index = lookup.nonAsciiKeys.binarySearch(first)
                    if (index >= 0) lookup.nonAscii[index] else null
                }
            if (candidates == null) continue
            // Per-initial entries are in the original region order, not text occurrence order.
            for (keyword in candidates) {
                if (keyword.priority >= best) break
                val word = keyword.word
                if (word.length > lower.length - start) continue
                val end = start + word.length
                if (first.code < 128 && ((start > 0 && lower[start - 1] in 'a'..'z') ||
                        (end < lower.length && lower[end] in 'a'..'z'))) continue
                if (lower.regionMatches(start, word, 0, word.length)) {
                    best = keyword.priority
                    if (best == EARLY_REGIONS) return regions[best].first
                    break
                }
            }
        }
        return regions.getOrNull(best)?.first
    }

    private const val EARLY_REGIONS = 3
    private class Keyword(val priority: Int, val word: String)
    private class KeywordIndex(
        val ascii: Array<Array<Keyword>?>,
        val nonAsciiKeys: CharArray,
        val nonAscii: Array<Array<Keyword>>,
    )

    // A single small immutable alias index. No per-node cache, and flag/early-region lookups
    // do not initialize it. A primitive sorted non-ASCII key array avoids per-character boxing.
    private val keywordIndex by lazy {
        val byInitial = linkedMapOf<Char, MutableList<Keyword>>()
        for (priority in EARLY_REGIONS until regions.size) {
            for (word in regions[priority].second) {
                byInitial.getOrPut(word[0]) { ArrayList() }.add(Keyword(priority, word))
            }
        }
        val ascii = arrayOfNulls<Array<Keyword>>(128)
        val nonAsciiKeys = byInitial.keys.filter { it.code >= 128 }.sorted().toCharArray()
        for ((first, entries) in byInitial) {
            if (first.code < ascii.size) ascii[first.code] = entries.toTypedArray()
        }
        KeywordIndex(ascii, nonAsciiKeys, Array(nonAsciiKeys.size) { byInitial.getValue(nonAsciiKeys[it]).toTypedArray() })
    }

    private const val REGIONAL_A = 0x1F1E6
    private const val REGIONAL_Z = 0x1F1FF

    /** Latin keywords match whole words only, so "usa" never matches inside "jerusalem". */
    private fun containsKeyword(text: String, word: String): Boolean {
        var at = text.indexOf(word)
        if (word[0].code >= 128) return at >= 0 // All current CJK aliases are literal substrings.
        while (at >= 0) {
            val end = at + word.length
            if ((at == 0 || text[at - 1] !in 'a'..'z') &&
                (end == text.length || text[end] !in 'a'..'z')) return true
            at = text.indexOf(word, at + 1)
        }
        return false
    }

    private val regions by lazy {
        listOf(
            "HK" to listOf("香港", "hong kong", "hongkong"),
            "TW" to listOf("台湾", "臺灣", "台灣", "taiwan"),
            "JP" to listOf("日本", "japan", "tokyo", "东京", "osaka", "大阪"),
            "SG" to listOf("新加坡", "singapore"),
            "US" to listOf("美国", "美國", "united states", "usa", "los angeles", "洛杉矶", "san jose", "seattle"),
            "KR" to listOf("韩国", "韓國", "korea", "首尔", "seoul"),
            "GB" to listOf("英国", "英國", "united kingdom", "london", "伦敦"),
            "DE" to listOf("德国", "德國", "germany", "frankfurt", "法兰克福"),
            "FR" to listOf("法国", "法國", "france", "paris"),
            "NL" to listOf("荷兰", "荷蘭", "netherlands", "amsterdam"),
            "CA" to listOf("加拿大", "canada"),
            "AU" to listOf("澳大利亚", "澳洲", "australia", "sydney"),
            // Before India: the Chinese name of Indonesia starts with that of India.
            "ID" to listOf("印度尼西亚", "印度尼西亞", "印尼", "雅加达", "雅加達", "indonesia", "jakarta"),
            "IN" to listOf("印度", "india"),
            "MO" to listOf("澳门", "澳門", "macau", "macao"),
        )
    }
}
