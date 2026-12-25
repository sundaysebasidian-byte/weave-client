package io.weave.client.ui

import io.weave.client.domain.TrafficFormat

// Core row IDs are strings, including valid IDs such as "overview" and "state".
// Separate key types prevent both duplicate-key crashes and slot reuse across transitions.
internal enum class ConnectionListSlot { OVERVIEW, STATE }

/** The controller may return more rows than we inspect. Never call a filtered prefix the whole list. */
internal fun connectionCountText(inspected: Int, uninspected: Int, matches: Int?): String {
    val population = inspected.toLong() + uninspected
    return when {
        matches == null -> "…/$population"
        uninspected == 0 && matches == inspected -> "$inspected"
        else -> "$matches/$population"
    }
}

/** No sample yet is different from a measured zero. */
internal fun connectionSummaryLabel(
    totals: Pair<Long, Long>?, inspected: Int, uninspected: Int, matches: Int?, rtl: Boolean = false,
): String? = totals?.let { (upload, download) ->
    val count = connectionCountText(inspected, uninspected, matches)
    val up = TrafficFormat.bytes(upload)
    val down = TrafficFormat.bytes(download)
    if (rtl) ConnectionTrafficLabel.format(up, down) + " · " + leftToRight(count) else "↑ $up · ↓ $down · $count"
}
