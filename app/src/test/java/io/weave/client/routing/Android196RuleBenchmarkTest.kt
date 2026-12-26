package io.weave.client.routing

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

class Android196RuleBenchmarkTest {
    @Test fun largeCommentHeavyRulePayload() {
        val text = "#0123456789abcdef0123456789abcdef\n".repeat(120_000) + "payload:\n  - DOMAIN-SUFFIX,example.invalid\n"
        val expected = listOf("DOMAIN-SUFFIX,example.invalid")
        val times = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        repeat(30) { pass ->
            for (version in if (pass % 2 == 0) listOf(0, 1) else listOf(1, 0)) {
                var actual: List<String>? = null
                val duration = measureNanoTime {
                    actual = if (version == 0) PriorPlainRulePayload.read(text) else PlainRulePayload.read(text)
                }
                assertEquals(expected, actual)
                if (pass >= 10) times[version].add(duration)
            }
        }
        println("BUILD196 comment-heavy rule candidate prior/current median ns = ${times.map { it.sorted()[10] }}")
    }
}

private object PriorPlainRulePayload {
    private const val HEADER = "payload:"

    /** The full parser refuses larger documents. */
    private const val MAX_ITEMS = 149_000

    fun read(body: String): List<String>? {
        var header = false
        var indent = -1
        val items = ArrayList<String>(if (body.length < 64) 4 else body.length / 24)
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
            items += item(body, start + 2, end) ?: return null
            if (items.size > MAX_ITEMS) return null
        }
        return items.takeIf { header && it.isNotEmpty() }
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
