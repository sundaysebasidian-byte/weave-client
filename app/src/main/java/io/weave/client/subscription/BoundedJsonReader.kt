package io.weave.client.subscription

/** Strict, bounded RFC 8259 JSON parser (pure JVM, supports `\/` and `\uXXXX` escapes). */
internal class BoundedJsonReader private constructor(private val input: String, private val relaxed: Boolean) {
    private var index = 0
    private var remaining = MAX_NODES

    private fun fail(): Nothing = throw SubscriptionImportException("JSON 配置格式无效或超过安全解析限制")

    private fun skipWhitespace() {
        while (index < input.length) {
            when (input[index]) {
                ' ', '\t', '\r', '\n' -> index++
                '/' -> if (!relaxed || !skipComment()) return
                else -> return
            }
        }
    }

    private fun skipComment(): Boolean {
        val end = when (input.getOrNull(index + 1)) {
            '/' -> {
                var cursor = index + 2
                while (cursor < input.length && input[cursor] != '\r' && input[cursor] != '\n') cursor++
                cursor
            }
            '*' -> input.indexOf("*/", index + 2).let { if (it < 0) fail() else it + 2 }
            else -> return false
        }
        index = if (end < 0) input.length else end
        return true
    }

    private fun readRoot(): Any? {
        skipWhitespace()
        val result = when (input.getOrNull(index)) {
            '{' -> readObject(0)
            '[' -> if (relaxed) readArray(0) else fail()
            else -> fail()
        }
        skipWhitespace()
        if (index != input.length) fail()
        return result
    }

    private fun readValue(depth: Int): Any? {
        if (depth > MAX_DEPTH || --remaining < 0) fail()
        skipWhitespace()
        if (index >= input.length) fail()
        return when (input[index]) {
            '{' -> readObject(depth + 1)
            '[' -> readArray(depth + 1)
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            '-', in '0'..'9' -> readNumber()
            else -> fail()
        }
    }

    private fun readObject(depth: Int): Map<String, Any?> {
        if (depth > MAX_DEPTH) fail()
        index++ // '{'
        val result = LinkedHashMap<String, Any?>()
        skipWhitespace()
        if (index < input.length && input[index] == '}') {
            index++
            return result
        }
        while (true) {
            skipWhitespace()
            if (relaxed && input.getOrNull(index) == '}') {
                index++
                return result
            }
            if (index >= input.length || input[index] != '"') fail()
            val key = readString()
            skipWhitespace()
            if (index >= input.length || input[index] != ':') fail()
            index++
            if (key in result) fail()
            result[key] = readValue(depth)
            skipWhitespace()
            if (index >= input.length) fail()
            when (input[index]) {
                ',' -> index++
                '}' -> {
                    index++
                    return result
                }
                else -> fail()
            }
        }
    }

    private fun readArray(depth: Int): List<Any?> {
        if (depth > MAX_DEPTH) fail()
        index++ // '['
        val result = ArrayList<Any?>()
        skipWhitespace()
        if (index < input.length && input[index] == ']') {
            index++
            return result
        }
        while (true) {
            skipWhitespace()
            if (relaxed && input.getOrNull(index) == ']') {
                index++
                return result
            }
            result.add(readValue(depth))
            skipWhitespace()
            if (index >= input.length) fail()
            when (input[index]) {
                ',' -> index++
                ']' -> {
                    index++
                    return result
                }
                else -> fail()
            }
        }
    }

    private fun readString(): String {
        index++ // '"'
        val start = index
        while (index < input.length) {
            val ch = input[index]
            if (ch == '"') return input.substring(start, index++)
            if (ch == '\\' || ch in '\uD800'..'\uDFFF') break
            if (ch < ' ') fail()
            index++
        }
        val out = StringBuilder().append(input, start, index)
        while (index < input.length) {
            val ch = input[index++]
            when {
                ch == '"' -> return checkedJsonString(out)
                ch == '\\' -> {
                    if (index >= input.length) fail()
                    when (val esc = input[index++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 > input.length) fail()
                            var code = 0
                            repeat(4) {
                                val digit = hexValue(input[index++])
                                if (digit < 0) fail()
                                code = (code shl 4) or digit
                            }
                            out.append(code.toChar())
                        }
                        else -> fail()
                    }
                }
                ch < ' ' -> fail()
                else -> out.append(ch)
            }
        }
        fail()
    }

    // A lone escaped surrogate must not turn into a replacement character during UTF-8 storage.
    private fun checkedJsonString(out: StringBuilder): String {
        var offset = 0
        while (offset < out.length) {
            val ch = out[offset++]
            if (ch.isHighSurrogate()) {
                if (offset == out.length || !out[offset++].isLowSurrogate()) fail()
            } else if (ch.isLowSurrogate()) fail()
        }
        return out.toString()
    }

    private fun readLiteral(token: String, value: Any?): Any? {
        if (!input.regionMatches(index, token, 0, token.length)) fail()
        index += token.length
        return value
    }

    private fun readNumber(): Number {
        val start = index
        if (input[index] == '-') index++
        if (index >= input.length) fail()
        if (input[index] == '0') {
            index++
        } else if (input[index] in '1'..'9') {
            while (index < input.length && input[index] in '0'..'9') index++
        } else {
            fail()
        }
        var floating = false
        if (index < input.length && input[index] == '.') {
            floating = true
            index++
            if (index >= input.length || input[index] !in '0'..'9') fail()
            while (index < input.length && input[index] in '0'..'9') index++
        }
        if (index < input.length && (input[index] == 'e' || input[index] == 'E')) {
            floating = true
            index++
            if (index < input.length && (input[index] == '+' || input[index] == '-')) index++
            if (index >= input.length || input[index] !in '0'..'9') fail()
            while (index < input.length && input[index] in '0'..'9') index++
        }
        if (!floating) {
            // The grammar has already admitted only ASCII integer digits. Accumulate
            // in the negative range to preserve Long.MIN_VALUE without a token String.
            val negative = input[start] == '-'
            val limit = if (negative) Long.MIN_VALUE else -Long.MAX_VALUE
            val multMin = limit / 10
            var result = 0L
            var pos = if (negative) start + 1 else start
            while (pos < index) {
                val digit = input[pos] - '0'
                if (result < multMin) break
                val multiplied = result * 10
                if (multiplied < limit + digit) break
                result = multiplied - digit
                pos++
            }
            if (pos == index) return if (negative) result else -result
        }
        // Overflow and floating tokens retain exactly the JVM's original conversion.
        return input.substring(start, index).toDoubleOrNull()?.takeIf(Double::isFinite) ?: fail()
    }

    private fun hexValue(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    companion object {
        private const val MAX_DEPTH = 40
        private const val MAX_NODES = 150_000
        private const val MAX_CHARS = 5 * 1024 * 1024

        @Suppress("UNCHECKED_CAST")
        fun parseObject(input: String): Map<String, Any?> = parse(input, relaxed = false) as Map<String, Any?>

        /**
         * Client configurations are hand-edited: sing-box and Xray both load files with comments
         * and trailing commas, and some exports are a list. The size and depth limits still apply.
         */
        fun parseDocument(input: String): Any? = parse(input, relaxed = true)

        private fun parse(input: String, relaxed: Boolean): Any? {
            if (input.length > MAX_CHARS) {
                throw SubscriptionImportException("JSON 配置格式无效或超过安全解析限制")
            }
            return BoundedJsonReader(input, relaxed).readRoot()
        }
    }
}
