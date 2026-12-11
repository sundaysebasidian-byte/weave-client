package io.weave.client.ui

/**
 * A search term prepared once per query that answers exactly what
 * `haystack.contains(term, ignoreCase = true)` answers, without the four case-mapping calls
 * that the JVM and ART make for every character pair at every start position.
 *
 * Both runtimes treat two UTF-16 chars as equal ignoring case when they are equal, their
 * uppercase forms are equal, or the lowercase forms of their uppercase forms are equal. That is
 * the same as comparing `lower(upper(c))` for each char, which is what [FOLD] holds. Terms that
 * contain a surrogate keep the platform comparison, because newer JVMs fold supplementary
 * characters by code point.
 */
internal class CaseFoldNeedle(val term: String) {
    // A character with case cannot fold to an ASCII digit, space, or punctuation. For
    // numeric node IDs / endpoints, platform literal search needs no case table at all.
    private val literal = term.all { it.code in 32..126 && it !in 'a'..'z' && it !in 'A'..'Z' }
    private val folded: CharArray? =
        if (literal || term.any(Char::isSurrogate)) null else CharArray(term.length) { FOLD[term[it].code] }

    fun foundIn(haystack: String): Boolean {
        if (literal) return haystack.contains(term)
        val needle = folded ?: return haystack.contains(term, ignoreCase = true)
        val size = needle.size
        if (size == 0) return true
        val last = haystack.length - size
        if (last < 0) return false
        val first = needle[0]
        val fold = FOLD
        var start = 0
        while (start <= last) {
            if (fold[haystack[start].code] == first) {
                var offset = 1
                while (offset < size && fold[haystack[start + offset].code] == needle[offset]) offset++
                if (offset == size) return true
            }
            start++
        }
        return false
    }

    private companion object {
        val FOLD: CharArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
            CharArray(65_536) { code -> code.toChar().uppercaseChar().lowercaseChar() }
        }
    }
}
