package io.weave.client.subscription.convert

import io.weave.client.subscription.SubscriptionImportException
import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * What a `proxy-providers` entry does to its nodes, applied once at import in the core's order:
 * filters, then fixed values, then renaming. Afterwards the nodes no longer depend on the provider.
 */
internal class ProviderRules private constructor(
    val headers: Map<String, List<String>>,
    private val filters: List<Pattern>,
    private val excludes: List<Pattern>,
    private val excludedTypes: Set<String>,
    private val fixedValues: Map<String, Any?>,
    private val renames: List<Pair<Pattern, String>>,
    private val prefix: String,
    private val suffix: String,
) {
    private val changesNodes = fixedValues.isNotEmpty() || renames.isNotEmpty() || prefix.isNotEmpty() || suffix.isNotEmpty()

    fun apply(nodes: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val candidates = nodes.filter { node ->
            val name = node["name"].toString()
            node["type"].toString().lowercase() !in excludedTypes && excludes.none { it.finds(name) }
        }
        val selected = if (filters.isEmpty()) candidates else {
            // The order of several filters decides the order of the nodes.
            val taken = BooleanArray(candidates.size)
            filters.flatMap { filter ->
                candidates.filterIndexed { index, node ->
                    (!taken[index] && filter.finds(node["name"].toString())).also { if (it) taken[index] = true }
                }
            }
        }
        if (selected.isEmpty() && nodes.isNotEmpty()) throw SubscriptionImportException("节点集合未返回可用节点，原订阅已保留")
        if (!changesNodes) return selected
        return selected.map { node ->
            var name = node["name"].toString()
            for ((pattern, target) in renames) name = pattern.replaceAll(name, target)
            LinkedHashMap(node).apply {
                putAll(fixedValues)
                put("name", prefix + name + suffix)
            }
        }
    }

    companion object {
        /** Every override that is a plain value of the node, in the core's own spelling. */
        val VALUE_OVERRIDES = setOf(
            "tfo", "mptcp", "udp", "udp-over-tcp", "up", "down", "dialer-proxy", "skip-cert-verify",
            "name-cert-verify", "interface-name", "routing-mark", "ip-version",
        )
        private const val UNSUPPORTED = "节点集合包含暂不支持的覆盖字段，请导入完整节点文件"

        @Suppress("UNCHECKED_CAST")
        fun read(provider: Map<*, *>): ProviderRules {
            val rules = provider as Fields
            val overrides = when (val value = rules["override"]) {
                null -> emptyMap()
                is Map<*, *> -> value as Fields
                else -> throw SubscriptionImportException(UNSUPPORTED)
            }
            if (overrides["override-expr"] != null) throw SubscriptionImportException(UNSUPPORTED)
            val values = LinkedHashMap<String, Any?>()
            rules.text("dialer-proxy")?.let { values["dialer-proxy"] = it }
            for (key in VALUE_OVERRIDES) overrides[key]?.let { values[key] = it }
            return ProviderRules(
                headers = rules.obj("header").orEmpty().mapValues { (_, value) ->
                    (value as? List<*> ?: listOf(value)).mapNotNull { it?.toString() }
                }.filterValues { it.isNotEmpty() },
                filters = patterns(rules.text("filter")),
                excludes = patterns(rules.text("exclude-filter")),
                excludedTypes = rules.text("exclude-type").orEmpty().lowercase().split('|').map(String::trim).filter(String::isNotEmpty).toSet(),
                fixedValues = values,
                renames = overrides.objects("proxy-name").map { compile(it.text("pattern").orEmpty()) to (it["target"]?.toString().orEmpty()) },
                prefix = overrides["additional-prefix"]?.toString().orEmpty(),
                suffix = overrides["additional-suffix"]?.toString().orEmpty(),
            )
        }

        private fun patterns(value: String?): List<Pattern> = value?.split('`')?.map(::compile).orEmpty()

        private fun compile(value: String): Pattern = try {
            Pattern.compile(value)
        } catch (_: PatternSyntaxException) {
            throw SubscriptionImportException("节点集合带有导入过滤条件，请使用不含过滤条件的节点订阅")
        }

        private fun Pattern.finds(name: String) = matcher(Budget(name)).find()

        /** The core's replacement syntax: `$1`, `${name}`, `$&` and `$$`. */
        private fun Pattern.replaceAll(name: String, target: String): String {
            val matcher = matcher(Budget(name))
            val out = StringBuilder()
            var last = 0
            while (matcher.find()) {
                out.append(name, last, matcher.start()).append(expand(target, matcher, name))
                last = matcher.end()
            }
            return out.append(name, last, name.length).toString()
        }

        private fun expand(target: String, match: Matcher, name: String): String = REFERENCE.replace(target) { reference ->
            val key = reference.groupValues[1].ifEmpty { reference.groupValues[2] }
            when {
                reference.value == "\$\$" -> "$"
                reference.value == "\$&" -> name.substring(match.start(), match.end())
                key.toIntOrNull() != null -> key.toInt().takeIf { it <= match.groupCount() }?.let { number ->
                    if (match.start(number) < 0) "" else name.substring(match.start(number), match.end(number))
                } ?: reference.value
                else -> runCatching { match.group(key).orEmpty() }.getOrDefault(reference.value)
            }
        }

        private val REFERENCE = Regex("\\$(?:\\$|&|(\\d+)|\\{([A-Za-z0-9_]+)\\})")

        /** The expression comes from the provider; stop one that would backtrack for minutes. */
        private class Budget(private val text: String) : CharSequence {
            private var reads = 200_000
            override val length get() = text.length
            override fun get(index: Int): Char {
                if (--reads < 0) throw SubscriptionImportException("节点集合带有导入过滤条件，请使用不含过滤条件的节点订阅")
                return text[index]
            }
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.subSequence(startIndex, endIndex)
            override fun toString() = text
        }
    }
}
