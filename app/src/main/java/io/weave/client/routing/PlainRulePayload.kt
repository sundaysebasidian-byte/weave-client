package io.weave.client.routing

/**
 * Reads the usual form of a published rule list, one `payload:` key over a flat list, straight from
 * the text. A list of 100,000 entries otherwise builds several YAML objects per line first. Returns
 * null for anything whose YAML reading could differ from its text; the full parser decides then.
 */
internal object PlainRulePayload {
    private const val HEADER = "payload:"

    /** The full parser refuses larger documents. */
    private const val MAX_ITEMS = 149_000

    fun read(body: String): List<String>? {
        var header = false
        var indent = -1
        var items: ArrayList<String>? = null
        var lineStart = 0
        while (lineStart < body.length) {
            val newline = body.indexOf('\n', lineStart).let { if (it < 0) body.length else it }
            val end = if (newline > lineStart && body[newline - 1] == '\r') newline - 1 else newline
            var start = lineStart
            while (start < end && body[start] == ' ') start++
            val column = start - lineStart
            lineStart = newline + 1
            if (start == end) continue
            if (body[start] == '#') {
                if (!isPlainComment(body, start, end)) return null
                continue
            }
            if (!header) {
                if (column != 0 || end != HEADER.length + start || !body.startsWith(HEADER, start)) return null
                header = true
                continue
            }
            if (indent < 0) indent = column else if (indent != column) return null
            if (end - start < 3 || body[start] != '-' || body[start + 1] != ' ') return null
            val value = item(body, start + 2, end) ?: return null
            // Leading comments are not entries. Estimate only after the first actual
            // item; otherwise a large comment block allocates a large empty array.
            val values = items ?: ArrayList<String>(minOf(MAX_ITEMS, maxOf(4, (body.length - start) / 24)))
                .also { items = it }
            values.add(value)
            if (values.size > MAX_ITEMS) return null
        }
        return items?.takeIf { header && it.isNotEmpty() }
    }

    /** Leaves characters that YAML refuses, or reads as another line break, to the full parser. */
    private fun isPlainComment(body: String, start: Int, end: Int): Boolean {
        for (index in start until end) {
            val char = body[index]
            if (char !in ' '..'~' && (char.code !in 0xA0..0xD7FF || char == '\u2028' || char == '\u2029')) return false
        }
        return true
    }

    private fun item(body: String, start: Int, end: Int): String? {
        val quote = body[start]
        if (quote == '\'' || quote == '"') {
            if (end - start < 3 || body[end - 1] != quote) return null
            for (index in start + 1 until end - 1) {
                val char = body[index]
                if (char == quote || char == '\\' || char !in ' '..'~') return null
            }
            return body.substring(start + 1, end - 1)
        }
        // These shapes are strings in YAML. A slash cannot be part of a number, date or constant.
        var separated = false
        var slash = false
        for (index in start until end) {
            when (body[index]) {
                in 'a'..'z', in 'A'..'Z', in '0'..'9', '-', '_' -> Unit
                '.', ',' -> separated = true
                '/' -> slash = true
                ':' -> if (index + 1 == end) return null
                else -> return null
            }
        }
        val letterFirst = quote in 'a'..'z' || quote in 'A'..'Z'
        val digitFirst = quote in '0'..'9'
        return if (letterFirst && (separated || slash) || digitFirst && slash) body.substring(start, end) else null
    }
}
