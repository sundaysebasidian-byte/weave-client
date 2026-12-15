package io.weave.client.ui

/**
 * A search term prepared once per query that answers exactly what
 * `haystack.contains(term, ignoreCase = true)` answers, without the four case-mapping calls
 * that the JVM and ART make for every character pair at every start position.
 *
 * Both runtimes treat two UTF-16 chars as equal ignoring case when they are equal, their
 * uppercase forms are equal, or the lowercase forms of their uppercase forms are equal. That is
 * the same as comparing `lower(upper(c))` for each char, which is what [fold] memoizes. Terms that
 * contain a surrogate keep the platform comparison, because newer JVMs fold supplementary
 * characters by code point.
 */
internal class CaseFoldNeedle(val term: String) {
    // Digits have no upper/lower-case aliases. Don't even initialize the table in a numeric search.
    private val literal = term.all { it in '0'..'9' }
    private val folded: CharArray? = if (literal || term.any(Char::isSurrogate)) null
        else CharArray(term.length) { fold(term[it]) }

    fun foundIn(haystack: String): Boolean {
        if (literal) return haystack.indexOf(term) >= 0
        val needle = folded ?: return haystack.contains(term, ignoreCase = true)
        val size = needle.size
        val last = haystack.length - size
        if (last < 0) return false
        val first = needle[0]
        var start = 0
        while (start <= last) {
            if (fold(haystack[start]) == first) {
                var offset = 1
                while (offset < size && fold(haystack[start + offset]) == needle[offset]) offset++
                if (offset == size) return true
            }
            start++
        }
        return false
    }

    private companion object {
        // Do not eagerly map all 65,536 characters on the first keystroke. JVM char reads and
        // writes are atomic: a concurrent miss only repeats the same pure calculation. U+0000
        // remains a miss and still compares correctly. No labels or queries are retained.
        private object Table { val chars = CharArray(65_536) }

        fun fold(ch: Char): Char {
            val chars = Table.chars
            val known = chars[ch.code]
            if (known != '\u0000') return known
            val value = ch.uppercaseChar().lowercaseChar()
            chars[ch.code] = value
            return value
        }
    }
}
