package io.weave.client.subscription.convert

/**
 * Writes converted nodes with every string quoted, so no value can be taken for another YAML type
 * or for syntax, and the direct reader of stored subscriptions always understands the result.
 */
internal object QuotedNodeYaml {
    private fun Char.asciiLetter() = this in 'A'..'Z' || this in 'a'..'z'
    private fun plainKey(name: String): Boolean {
        if (name.isEmpty() || !name[0].asciiLetter()) return false
        for (index in 1 until name.length) {
            val ch = name[index]
            if (!ch.asciiLetter() && ch !in '0'..'9' && ch != '_' && ch != '-') return false
        }
        return true
    }

    fun write(nodes: List<Map<String, Any?>>): String = buildString {
        appendLine("proxies:")
        nodes.forEach { node -> map(node, 4, firstPrefix = "  - ") }
    }

    private fun StringBuilder.map(values: Map<*, *>, indent: Int, firstPrefix: String? = null) {
        var prefix = firstPrefix
        for ((key, value) in values) {
            if (prefix != null) append(prefix) else repeat(indent) { append(' ') }
            prefix = null
            val name = key as String
            if (plainKey(name)) append(name) else quote(name)
            append(':')
            when (value) {
                is Map<*, *> -> {
                    append('\n')
                    map(value, indent + 2)
                }
                is List<*> -> {
                    append('\n')
                    for (item in value) {
                        repeat(indent) { append(' ') }
                        append("- ")
                        scalar(item)
                        append('\n')
                    }
                }
                else -> { append(' '); scalar(value); append('\n') }
            }
        }
    }

    private fun StringBuilder.scalar(value: Any?) {
        if (value is String) quote(value) else append(value.toString())
    }

    /** Single quotes would fold the line breaks of a certificate into spaces. */
    private fun StringBuilder.quote(value: String) {
        if ('\n' in value) {
            append('"')
            var start = 0
            for (index in value.indices) {
                val replacement = when (value[index]) {
                    '\\' -> "\\\\"
                    '"' -> "\\\""
                    '\n' -> "\\n"
                    else -> continue
                }
                append(value, start, index)
                append(replacement)
                start = index + 1
            }
            append(value, start, value.length).append('"')
        } else {
            append('\'')
            var start = 0
            var index = value.indexOf('\'')
            while (index >= 0) {
                append(value, start, index)
                append("''")
                start = index + 1
                index = value.indexOf('\'', start)
            }
            append(value, start, value.length).append('\'')
        }
    }
}
