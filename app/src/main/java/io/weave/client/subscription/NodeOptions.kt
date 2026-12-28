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
    val labels = json.optJSONObject("aliases")
    val hidden = json.optJSONArray("hidden")
    return copy(
        aliases = labels?.keys()?.asSequence()?.associateWith { labels.getString(it) }.orEmpty(),
        hiddenIds = if (hidden == null) emptySet() else (0 until hidden.length()).mapTo(hashSetOf(), hidden::getString),
        maxMultiplier = if (json.has("limit")) json.getDouble("limit") else null,
    )
}

internal fun multiplierLabel(value: Double): String =
    java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString() + "×"
