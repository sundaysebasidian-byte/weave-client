package io.weave.client.ui

/** Bounds pasted text without leaving half of a UTF-16 supplementary character. */
internal fun boundedSearchInput(value: String, maxChars: Int): String {
    if (value.length <= maxChars) return value
    val end = if (maxChars > 0 && value[maxChars - 1].isHighSurrogate() && value[maxChars].isLowSurrogate()) {
        maxChars - 1
    } else maxChars
    return value.substring(0, end)
}

/** Delimiters can come from a keyboard, IME, or pasted text. Each term must match the same row. */
internal class WeaveSearchTerms(query: String) {
    private val terms = query.split(whitespace).filter { it.isNotEmpty() }.distinct()
    private val needles = terms.map { term ->
        val ascii = buildString(term.length) {
            for (ch in term) append(if (ch in '！'..'～') (ch.code - 0xfee0).toChar() else ch)
        }
        Word(CaseFoldNeedle(term), ascii.takeIf { it != term }?.let(::CaseFoldNeedle),
            atNumberStart = terms.size > 1 && term.isDecimalNumber())
    }.sortedByDescending { it.atNumberStart } // Reject mismatched numbers before scanning common name prefixes.

    val empty: Boolean get() = needles.isEmpty()

    fun matchesOne(label: String): Boolean = needles.all { it.inText(label) }

    fun matchesEitherField(first: String, second: String): Boolean =
        needles.all { it.inText(first) || it.inText(second) }

    fun matchesWords(labels: List<String>, context: List<String> = emptyList()): Boolean =
        needles.all { word -> labels.any(word::inText) || context.any(word::inText) }

    private class Word(
        private val raw: CaseFoldNeedle,
        private val ascii: CaseFoldNeedle?,
        val atNumberStart: Boolean,
    ) {
        fun inText(text: String): Boolean = matches(raw, text) || (ascii != null && matches(ascii, text))

        private fun matches(needle: CaseFoldNeedle, text: String): Boolean {
            if (!atNumberStart) return needle.foundIn(text)
            // In a phrase, “Fixture 42” may find 420 but should not find 142.
            var index = text.indexOf(needle.term)
            while (index >= 0) {
                if (index == 0 || !Character.isDigit(text.codePointBefore(index))) return true
                index = text.indexOf(needle.term, index + 1)
            }
            return false
        }
    }

    private fun String.isDecimalNumber(): Boolean {
        var index = 0
        while (index < length) {
            val code = codePointAt(index)
            if (!Character.isDigit(code)) return false
            index += Character.charCount(code)
        }
        return true
    }

    private companion object {
        val whitespace = Regex("[\\s\\p{Z}]+")
    }
}
