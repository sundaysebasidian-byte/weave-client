package io.weave.client.subscription

import org.json.JSONArray
import org.json.JSONObject

// An ASCII word or a decimal fragment beside the number is usually a model, version or resolution.
private const val NUMBER = """([0-9]{1,5}(?:\.[0-9]{1,4})?)"""
private const val MULTIPLIER_SUFFIX = '倍'
private val multiplierPattern = java.util.regex.Pattern.compile(
    """(?<![A-Za-z0-9.])(?:$NUMBER\s*[xX×$MULTIPLIER_SUFFIX]|[xX×]\s*$NUMBER)(?![A-Za-z0-9.])""",
)

internal fun nodeMultiplier(name: String): Double? {
    // Every accepted multiplier contains an explicit marker. Most catalog labels do not.
    // Keep the exact regex for all possible matches, including Unicode and conflicting values.
    if ('x' !in name && 'X' !in name && '×' !in name && MULTIPLIER_SUFFIX !in name) return null
    var value: Double? = null
    val match = multiplierPattern.matcher(name)
    while (match.find()) {
        val next = (match.group(1) ?: match.group(2))?.toDoubleOrNull() ?: return null
        if (next <= 0 || value != null && value != next) return null
        value = next
    }
    return value
}

internal fun SubscriptionOptions.encodeNodeOptions(): String? {
    if (aliases.isEmpty() && hiddenIds.isEmpty() && maxMultiplier == null) return null
    return JSONObject().put("aliases", JSONObject(aliases)).put("hidden", JSONArray(hiddenIds))
        .put("limit", maxMultiplier).toString()
}

internal fun SubscriptionOptions.withNodeOptions(text: String): SubscriptionOptions {
    val json = JSONObject(text)
    val labels = json.opt("aliases")
    val hidden = json.opt("hidden")
    val limit = json.opt("limit")
    require(labels !== JSONObject.NULL && hidden !== JSONObject.NULL && limit !== JSONObject.NULL)
    return withNodeOptionFields(
        if (labels is JSONObject) labels.keys().asSequence().associateWith { labels.get(it) } else labels,
        if (hidden is JSONArray) (0 until hidden.length()).map(hidden::get) else hidden,
        limit,
    )
}

/** Missing fields are legacy defaults. A present wrong type cannot erase stored restrictions. */
internal fun SubscriptionOptions.withNodeOptionFields(aliases: Any?, hidden: Any?, limit: Any?): SubscriptionOptions {
    val names = when (aliases) {
        null -> emptyMap()
        is Map<*, *> -> aliases.entries.associate { entry ->
            require(entry.key is String && entry.value is String)
            (entry.key as String) to (entry.value as String)
        }
        else -> throw IllegalArgumentException("Invalid node aliases")
    }
    val ids = when (hidden) {
        null -> emptySet()
        is List<*> -> hidden.mapTo(hashSetOf()) { require(it is String); it }
        else -> throw IllegalArgumentException("Invalid hidden nodes")
    }
    val multiplier = if (limit == null) null else {
        require(limit is Number)
        limit.toDouble()
    }
    return copy(aliases = names, hiddenIds = ids, maxMultiplier = multiplier)
}

/** Automatic selection must not discard an unreadable local filter. Explicit fixed routes are separate. */
internal fun StoredSubscription.excludesAutomatic(node: StoredNode): Boolean =
    optionsUnreadable || options.hides(node) || options.exceedsLimit(node.name)

internal fun StoredSubscription.automaticExcludedNames(
    rows: List<Map<String, Any?>>, loadNodes: () -> Map<String, StoredNode>,
): List<String> {
    if (optionsUnreadable) return rows.mapNotNull { it["name"]?.toString() }
    val individual = if (options.hiddenIds.isEmpty()) emptySet() else {
        val indexed = loadNodes()
        options.hiddenIds.mapNotNullTo(hashSetOf()) { indexed[it]?.name }
    }
    if (individual.isEmpty() && options.hiddenWords.isEmpty() && options.maxMultiplier == null) return emptyList()
    return rows.mapNotNull { row ->
        row["name"]?.toString()?.takeIf { it in individual || options.hides(it) || options.exceedsLimit(it) }
    }
}

internal fun multiplierLabel(value: Double): String =
    java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString() + "×"
