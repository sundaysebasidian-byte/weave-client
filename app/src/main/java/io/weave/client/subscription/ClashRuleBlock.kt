package io.weave.client.subscription

/**
 * An import reads only the node sections, yet provider files often carry thousands of routing
 * rules, and each of them would become a YAML event, a tree node and a copied string first.
 */
internal object ClashRuleBlock {
    private const val HEADER = "rules:\n"

    /** Drops the leading run of ordinary `- TYPE,...` lines below a root `rules:` key. */
    fun skip(text: String): String {
        val header = if (text.startsWith(HEADER)) 0 else text.indexOf("\n$HEADER").let { if (it < 0) return text else it + 1 }
        val start = header + HEADER.length
        var position = start
        var last = start
        while (position < text.length) {
            val end = text.indexOf('\n', position)
            // An unterminated last line and everything that is not a plain rule stay for the full parser.
            if (end < 0 || !isPlainRule(text, position, end)) break
            last = position
            position = end + 1
        }
        // The last one stays: the line after it may continue its text.
        if (last == start) return text
        return StringBuilder(text.length - (last - start)).append(text, 0, start).append(text, last, text.length).toString()
    }

    private fun isPlainRule(text: String, from: Int, end: Int): Boolean {
        var index = from
        while (index < end && text[index] == ' ') index++
        if (index + 3 > end || text[index] != '-' || text[index + 1] != ' ' || text[index + 2] !in 'A'..'Z') return false
        index += 2
        var fields = 1
        while (index < end) {
            val char = text[index]
            val next = if (index + 1 < end) text[index + 1] else '\u0000'
            when {
                char == ',' -> fields++
                char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' -> Unit
                char == '-' || char == '.' || char == '/' || char == '_' || char == '+' -> Unit
                char == ' ' -> if (next == '\u0000' || next == ' ' || next == '#') return false
                char == ':' -> if (next == '\u0000' || next == ' ') return false
                char.isHighSurrogate() -> if (next.isLowSurrogate()) index++ else return false
                char.code in 0xA0..0xD7FF && char != '\u2028' && char != '\u2029' -> Unit
                char.code in 0xE000..0xFFFD && char != '\uFEFF' -> Unit
                else -> return false
            }
            index++
        }
        return fields > 1
    }
}
