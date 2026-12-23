package io.weave.client.subscription.convert

/**
 * Writes converted nodes with every string quoted, so no value can be taken for another YAML type
 * or for syntax, and the direct reader of stored subscriptions always understands the result.
 */
internal object QuotedNodeYaml {
    private val PLAIN_KEY = Regex("[A-Za-z][A-Za-z0-9_-]*")

    fun write(nodes: List<Map<String, Any?>>): String = buildString {
        appendLine("proxies:")
        nodes.forEach { node -> map(node, 4, firstPrefix = "  - ") }
    }

    private fun StringBuilder.map(values: Map<*, *>, indent: Int, firstPrefix: String? = null) {
        var prefix = firstPrefix
        for ((key, value) in values) {
            append(prefix ?: " ".repeat(indent))
            prefix = null
            val name = key as String
            append(if (PLAIN_KEY.matches(name)) name else quote(name)).append(':')
            when (value) {
                is Map<*, *> -> {
                    append('\n')
                    map(value, indent + 2)
                }
                is List<*> -> {
                    append('\n')
                    for (item in value) append(" ".repeat(indent)).append("- ").append(scalar(item)).append('\n')
                }
                else -> append(' ').append(scalar(value)).append('\n')
            }
        }
    }

    private fun scalar(value: Any?): String = if (value is String) quote(value) else value.toString()

    /** Single quotes would fold the line breaks of a certificate into spaces. */
    private fun quote(value: String) =
        if ('\n' in value) "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        else "'" + value.replace("'", "''") + "'"
}
