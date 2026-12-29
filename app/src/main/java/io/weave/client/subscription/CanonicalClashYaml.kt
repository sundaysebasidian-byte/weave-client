package io.weave.client.subscription

import java.util.IdentityHashMap
import java.util.regex.Matcher
import org.yaml.snakeyaml.resolver.Resolver

/**
 * Direct reader and writer for the block-style subset that [ClashYamlCodec] itself produces.
 *
 * Every stored subscription is in this form and is parsed again for each connection, reload and
 * refresh. Building the general YAML event and node trees for it dominates that work. Anything
 * outside the subset (anchors, folding, unusual scalars, other shapes) returns null and takes the
 * full codec, so the result is always the one the full codec would give.
 */
internal object CanonicalClashYaml {
    private const val MAX_VALUES = 150_000
    private const val MAX_DEPTH = 40
    private const val MAX_LENGTH = 5 * 1024 * 1024
    private const val PREFERRED_WIDTH = 80

    private object Unsupported : RuntimeException(null, null, false, false) {
        private fun readResolve(): Any = Unsupported
    }

    /** Characters the YAML emitter leaves unescaped and unquoted. */
    private fun printable(char: Char): Boolean = char in ' '..'~' ||
        char.code in 0xA0..0xD7FF && char != '\u2028' && char != '\u2029' ||
        char.code in 0xE000..0xFFFD && char != '\uFEFF'

    private fun simpleKey(text: String, start: Int, end: Int): Boolean {
        if (end - start !in 1..64) return false
        val first = text[start]
        if (first !in 'a'..'z' && first !in 'A'..'Z') return false
        for (index in start + 1 until end) {
            val char = text[index]
            if (char !in 'a'..'z' && char !in 'A'..'Z' && char !in '0'..'9' && char != '-' && char != '_') return false
        }
        return !reserved(text, start, end)
    }

    /** Any spelling of true, false or null; whether YAML resolves it depends on its case. */
    private fun reserved(text: String, start: Int, end: Int): Boolean = when (end - start) {
        4 -> text.regionMatches(start, "true", 0, 4, ignoreCase = true) ||
            text.regionMatches(start, "null", 0, 4, ignoreCase = true)
        5 -> text.regionMatches(start, "false", 0, 5, ignoreCase = true)
        else -> false
    }

    // Each reader or writer owns its matchers, and only allocates those actually used.
    // reset(value) restores the full input region just like a fresh matcher.
    private class NumericPatterns {
        private val integer = Resolver.INT.matcher("")
        private var floating: Matcher? = null
        private var typed: Matcher? = null

        fun numeric(value: String): Boolean {
            if (integer.reset(value).find()) return true
            val matcher = floating ?: Resolver.FLOAT.matcher("").also { floating = it }
            return matcher.reset(value).find()
        }

        fun typed(value: String): Boolean {
            val matcher = typed ?: ClashYamlCodec.TYPED_IN_CORE.matcher("").also { typed = it }
            return matcher.reset(value).matches()
        }
    }

    fun write(value: Map<String, Any?>): String? = try {
        StringBuilder(4096).also { Writer(it).map(value, 0, inline = false, depth = 0) }.toString()
    } catch (_: Unsupported) {
        null
    }

    fun read(text: String): Map<String, Any?>? {
        if (!text.startsWith("proxies:\n") || text.length > MAX_LENGTH) return null
        return try {
            Reader(text).root()
        } catch (_: Unsupported) {
            null
        }
    }

    private class Writer(private val out: StringBuilder) {
        // A collection that appears twice needs an anchor.
        private val seen = IdentityHashMap<Any, Any>()
        private var lineStart = 0
        private var numericPatterns: NumericPatterns? = null

        private fun numbers(): NumericPatterns =
            numericPatterns ?: NumericPatterns().also { numericPatterns = it }

        private fun enter(value: Any, depth: Int) {
            if (depth > MAX_DEPTH || seen.put(value, value) != null) throw Unsupported
        }

        private fun pad(count: Int) = repeat(count) { out.append(' ') }

        private fun newline() {
            out.append('\n')
            lineStart = out.length
        }

        private fun empty(value: Any, text: String, depth: Int) {
            enter(value, depth)
            out.append(text)
            newline()
        }

        fun map(value: Map<*, *>, indent: Int, inline: Boolean, depth: Int) {
            if (value.isEmpty()) throw Unsupported
            enter(value, depth)
            var continuesLine = inline
            for ((key, child) in value) {
                if (key !is String || !simpleKey(key, 0, key.length)) throw Unsupported
                if (!continuesLine) pad(indent)
                continuesLine = false
                out.append(key).append(':')
                when (child) {
                    is Map<*, *> -> if (child.isEmpty()) empty(child, " {}", depth) else {
                        newline()
                        map(child, indent + 2, inline = false, depth = depth + 1)
                    }
                    is List<*> -> if (child.isEmpty()) empty(child, " []", depth) else {
                        newline()
                        list(child, indent, depth + 1)
                    }
                    else -> {
                        out.append(' ')
                        scalar(child)
                        newline()
                    }
                }
            }
        }

        private fun list(value: List<*>, indent: Int, depth: Int) {
            enter(value, depth)
            for (child in value) {
                pad(indent)
                out.append('-')
                when (child) {
                    is Map<*, *> -> if (child.isEmpty()) empty(child, " {}", depth) else {
                        out.append(' ')
                        map(child, indent + 2, inline = true, depth = depth + 1)
                    }
                    is List<*> -> throw Unsupported
                    else -> {
                        out.append(' ')
                        scalar(child)
                        newline()
                    }
                }
            }
        }

        private fun scalar(value: Any?) {
            when (value) {
                null -> out.append("null")
                is Boolean, is Int, is Long -> out.append(value.toString())
                is String -> text(value)
                else -> throw Unsupported
            }
        }

        private fun text(value: String) {
            if (value.isEmpty()) {
                out.append("''")
                return
            }
            val first = value[0]
            if (first == ' ' || value[value.length - 1] == ' ') throw Unsupported
            var quote = when (first) {
                '#', ',', '[', ']', '{', '}', '&', '*', '!', '|', '>', '\'', '"', '%', '@', '`' -> true
                '-', '?', ':', '=', '<', '~', '.' -> throw Unsupported
                else -> false
            }
            var spaces = false
            var index = 0
            while (index < value.length) {
                val char = value[index]
                if (char.isHighSurrogate()) {
                    if (index + 1 == value.length || !value[index + 1].isLowSurrogate()) throw Unsupported
                    index += 2
                    continue
                }
                if (!printable(char)) throw Unsupported
                when (char) {
                    ' ' -> spaces = true
                    ':' -> if (index + 1 == value.length || value[index + 1] == ' ') quote = true
                    '#' -> if (index > 0 && value[index - 1] == ' ') quote = true
                }
                index++
            }
            // The emitter folds long scalars, but only at spaces.
            if (spaces && out.length - lineStart + value.length * 2 + 2 > PREFERRED_WIDTH) throw Unsupported
            if (first == '0' && value.length > 1 && value.all { it in '0'..'9' || it == '_' }) throw Unsupported
            if (!quote) {
                quote = if (first in '0'..'9' || first == '+') {
                    val patterns = numbers()
                    patterns.numeric(value) || patterns.typed(value)
                } else resolvesToConstant(value)
            }
            if (!quote) {
                out.append(value)
                return
            }
            out.append('\'')
            for (char in value) {
                if (char == '\'') out.append('\'')
                out.append(char)
            }
            out.append('\'')
        }

        private fun resolvesToConstant(value: String): Boolean = reserved(value, 0, value.length) && when (value) {
            "true", "True", "TRUE", "false", "False", "FALSE", "null", "Null", "NULL" -> true
            else -> false
        }
    }

    private class Reader(private val text: String) {
        /** First nonblank character of the current line, its end and its indentation. */
        private var position = 0
        private var end = 0
        private var indent = 0
        private var remaining = MAX_VALUES
        private var numericPatterns: NumericPatterns? = null

        private fun numbers(): NumericPatterns =
            numericPatterns ?: NumericPatterns().also { numericPatterns = it }

        private fun enterLine() {
            if (position >= text.length) {
                indent = -1
                return
            }
            end = text.indexOf('\n', position).let { if (it < 0) text.length else it }
            var start = position
            while (start < end && text[start] == ' ') start++
            if (start == end) throw Unsupported
            indent = start - position
            position = start
        }

        private fun nextLine() {
            position = end + 1
            enterLine()
        }

        fun root(): Map<String, Any?> {
            count(0)
            enterLine()
            val result = map(0, 0)
            if (indent != -1) throw Unsupported
            return result
        }

        private fun count(depth: Int) {
            if (depth > MAX_DEPTH || --remaining < 0) throw Unsupported
        }

        private fun atItem() = text[position] == '-' && position + 1 < end && text[position + 1] == ' '

        private fun map(level: Int, depth: Int): Map<String, Any?> {
            val result = LinkedHashMap<String, Any?>()
            while (indent == level && !atItem()) {
                var colon = position
                while (colon < end && text[colon] != ':') colon++
                if (colon == end || !simpleKey(text, position, colon)) throw Unsupported
                val key = text.substring(position, colon)
                if (result.containsKey(key)) throw Unsupported
                count(depth + 1)
                if (colon + 1 == end) {
                    nextLine()
                    result[key] = when {
                        indent > level -> if (atItem()) list(indent, depth + 1) else map(indent, depth + 1)
                        indent == level && atItem() -> list(level, depth + 1)
                        else -> null
                    }
                } else {
                    if (text[colon + 1] != ' ') throw Unsupported
                    result[key] = scalar(colon + 2)
                    nextLine()
                }
                if (indent > level) throw Unsupported
            }
            if (indent > level) throw Unsupported
            return result
        }

        private fun list(level: Int, depth: Int): List<Any?> {
            val result = ArrayList<Any?>()
            while (indent == level && atItem()) {
                count(depth + 1)
                val start = position + 2
                // A map entry begins with a simple key; anything else is one complete scalar.
                var cursor = start
                while (cursor < end && text[cursor] != ':' && text[cursor] != ' ' && text[cursor] != '\'') cursor++
                if (cursor < end && text[cursor] == ':' && (cursor + 1 == end || text[cursor + 1] == ' ')) {
                    position = start
                    indent = level + 2
                    result.add(map(level + 2, depth + 1))
                } else {
                    result.add(scalar(start))
                    nextLine()
                }
                if (indent > level) throw Unsupported
            }
            return result
        }

        private fun scalar(start: Int): Any? {
            if (start >= end) throw Unsupported
            val first = text[start]
            if (first == '\'') return quoted(start + 1, end)
            // The link converter writes WebSocket headers as one flow map.
            if (text.startsWith("{Host: '", start) && text[end - 1] == '}') {
                count(0)
                return LinkedHashMap<String, Any?>().apply { put("Host", quoted(start + 8, end - 1)) }
            }
            if (end - start == 2 && text.startsWith("[]", start)) return ArrayList<Any?>()
            if (end - start == 2 && text.startsWith("{}", start)) return LinkedHashMap<String, Any?>()
            when (first) {
                ' ', '#', ',', '[', ']', '{', '}', '&', '*', '!', '|', '>', '"', '%', '@', '`',
                '-', '?', ':', '=', '<', '~', '.', '+' -> throw Unsupported
            }
            requireText(start, end, plain = true)
            val value = text.substring(start, end)
            if (first in '0'..'9') {
                if (value.length <= 9 && value.all { it in '0'..'9' }) {
                    if (first == '0' && value.length > 1) throw Unsupported
                    return value.toInt()
                }
                if (numbers().numeric(value)) throw Unsupported
                return value
            }
            if (!reserved(value, 0, value.length)) return value
            return when (value) {
                "true", "True", "TRUE" -> true
                "false", "False", "FALSE" -> false
                "null", "Null", "NULL" -> null
                else -> throw Unsupported
            }
        }

        private fun requireText(from: Int, to: Int, plain: Boolean) {
            if (plain && text[to - 1] == ' ') throw Unsupported
            var index = from
            while (index < to) {
                val char = text[index]
                if (char.isHighSurrogate()) {
                    if (index + 1 >= to || !text[index + 1].isLowSurrogate()) throw Unsupported
                    index += 2
                    continue
                }
                if (!printable(char)) throw Unsupported
                if (plain && char == ':' && (index + 1 == to || text[index + 1] == ' ')) throw Unsupported
                if (plain && char == '#' && text[index - 1] == ' ') throw Unsupported
                index++
            }
        }

        private fun quoted(start: Int, limit: Int): String {
            val close = limit - 1
            if (close < start || text[close] != '\'') throw Unsupported
            var doubled = false
            var index = start
            while (index < close) {
                if (text[index] == '\'') {
                    if (index + 1 >= close || text[index + 1] != '\'') throw Unsupported
                    doubled = true
                    index++
                }
                index++
            }
            if (close > start) requireText(start, close, plain = false)
            val value = text.substring(start, close)
            return if (doubled) value.replace("''", "'") else value
        }
    }
}
