package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection

internal const val OTHER_APPS = -1

internal data class FlowExit(val kind: ConnectionRouteKind, val name: String = "") {
    companion object {
        val Other = FlowExit(ConnectionRouteKind.UNKNOWN, "other")
        fun of(terminal: String?) = when (terminal) {
            "DIRECT", "WEAVE-DIRECT" -> FlowExit(ConnectionRouteKind.DIRECT)
            "REJECT", "REJECT-DROP" -> FlowExit(ConnectionRouteKind.REJECT)
            null, "" -> FlowExit(ConnectionRouteKind.UNKNOWN)
            else -> FlowExit(ConnectionRouteKind.PROXY, terminal)
        }
    }
}

internal val CoreConnection.flowExit get() = FlowExit.of(observedTerminal ?: chain.firstOrNull())

internal const val PROXY_COLOR_COUNT = 4

/** Keep first-seen order, independent of traffic rank, filters and the current theme. */
internal fun assignProxySlots(known: Map<String, Int>, exits: Iterable<FlowExit>): Map<String, Int> {
    var updated: MutableMap<String, Int>? = null
    for (exit in exits) {
        if (exit.kind != ConnectionRouteKind.PROXY || exit.name in (updated ?: known)) continue
        val slots = updated ?: known.toMutableMap().also { updated = it }
        slots[exit.name] = slots.size % PROXY_COLOR_COUNT
    }
    return updated ?: known
}

internal val CoreConnection.trafficBytes get() = if (hasMeasuredCounters)
    saturatedSum(uploadBytes.coerceAtLeast(0), downloadBytes.coerceAtLeast(0)) else 0L

internal fun connectionHost(destination: String): String {
    val separator = destination.lastIndexOf(':')
    if (separator <= 0 || destination.substring(separator + 1).toIntOrNull() !in 1..65535) return destination
    val host = destination.substring(0, separator)
    return if (':' !in host || host.startsWith('[') && host.endsWith(']')) host else destination
}

/** A domain rule can contain the exact host already shown in the sheet title. */
internal fun detailRule(rule: String, host: String): String {
    val payload = rule.substringAfter(" · ")
    return if (host.isNotBlank() && payload.trimEnd('.').equals(host.trimEnd('.'), ignoreCase = true)) {
        rule.substringBefore(" · ", missingDelimiterValue = "")
    } else rule
}

internal data class FlowSelection(val app: Int? = null, val exit: FlowExit? = null)

internal data class FlowFilter(val selection: FlowSelection, val apps: List<Int>, val exits: List<FlowExit>) {
    fun matches(row: CoreConnection): Boolean {
        val uid = row.uid.coerceAtLeast(0)
        return when {
            selection.app == OTHER_APPS -> uid !in apps
            selection.app != null -> uid == selection.app
            selection.exit == FlowExit.Other -> row.flowExit !in exits
            else -> row.flowExit == selection.exit
        }
    }
}

internal data class FlowBand(
    val app: Int, val exit: FlowExit, val bytes: Long,
    val width: Float, val appY: Float, val exitY: Float,
)

internal data class TrafficFlow(
    val apps: List<Int>, val exits: List<FlowExit>, val bands: List<FlowBand>, val peak: Long,
    val owners: Map<Int, CoreConnection>, val height: Int, val observedExits: List<FlowExit>,
) {
    fun filter(selection: FlowSelection?): FlowFilter? {
        if (selection == null || selection.app !in apps && selection.exit !in exits) return null
        return FlowFilter(selection, if (selection.app == OTHER_APPS) apps else emptyList(),
            if (selection.exit == FlowExit.Other) exits else emptyList())
    }

    fun displayedExit(exit: FlowExit) = if (exit !in exits && FlowExit.Other in exits) FlowExit.Other else exit
}

/** Cap each aggregated app-to-exit band before stacking it at either end. */
internal fun trafficFlow(rows: List<CoreConnection>): TrafficFlow {
    val appTotals = mutableMapOf<Int, Long>()
    val exitTotals = mutableMapOf<FlowExit, Long>()
    val owners = mutableMapOf<Int, CoreConnection>()
    var peak = 0L
    for (row in rows) {
        val uid = row.uid.coerceAtLeast(0)
        val bytes = row.trafficBytes
        val exit = row.flowExit
        peak = maxOf(peak, bytes)
        appTotals[uid] = saturatedSum(appTotals[uid] ?: 0, bytes)
        exitTotals[exit] = saturatedSum(exitTotals[exit] ?: 0, bytes)
        // Only the oldest socket can vouch for every socket of a reused UID.
        val old = owners[uid]
        if (old == null || compareValues(row.startedAtInstant, old.startedAtInstant) < 0) owners[uid] = row
    }
    val observedExits = exitTotals.keys.toList()
    if (peak == 0L) return TrafficFlow(emptyList(), emptyList(), emptyList(), 0, emptyMap(), 0, observedExits)
    val apps = appTotals.keys.sortedWith(compareByDescending<Int> { appTotals[it] }.thenBy { it })
        .let { if (it.size <= 5) it else it.take(4) + OTHER_APPS }
    val ranked = exitTotals.keys.sortedWith(compareByDescending<FlowExit> { exitTotals[it] }
        .thenBy { it.kind }.thenBy { it.name })
    val exits = if (ranked.size <= 4) ranked else {
        val fixed = ranked.filter { it.kind == ConnectionRouteKind.DIRECT || it.kind == ConnectionRouteKind.REJECT }
        ranked.filter { it !in fixed }.take(3 - fixed.size) + fixed + FlowExit.Other
    }
    val weights = mutableMapOf<Pair<Int, FlowExit>, Long>()
    for (row in rows) {
        val app = row.uid.coerceAtLeast(0).takeIf { it in apps } ?: OTHER_APPS
        val exit = row.flowExit.takeIf { it in exits } ?: FlowExit.Other
        val key = app to exit
        weights[key] = saturatedSum(weights[key] ?: 0, row.trafficBytes)
    }
    val total = weights.values.sumOf { it.toDouble() }
    val maxWidth = if (weights.size == 1) 14f else 24f
    val widths = weights.mapValues { (_, bytes) ->
        (2f + (28 * (bytes / total)).toFloat()).coerceAtMost(maxWidth)
    }
    val height = maxOf(apps.size, exits.size) * 52
    // Sum in the original width-map insertion order without materializing a map per axis owner.
    val left = apps.mapIndexed { i, app ->
        var sum = 0f
        for ((key, width) in widths) if (key.first == app) sum += width
        app to ((i + 0.5f) * height / apps.size - sum / 2)
    }.toMap(mutableMapOf())
    val right = exits.mapIndexed { i, exit ->
        var sum = 0f
        for ((key, width) in widths) if (key.second == exit) sum += width
        exit to ((i + 0.5f) * height / exits.size - sum / 2)
    }.toMap(mutableMapOf())
    val bands = buildList {
        for (app in apps) for (exit in exits) {
            val width = widths[app to exit] ?: continue
            val a = left.getValue(app)
            val b = right.getValue(exit)
            add(FlowBand(app, exit, weights.getValue(app to exit), width, a + width / 2, b + width / 2))
            left[app] = a + width
            right[exit] = b + width
        }
    }
    return TrafficFlow(apps, exits, bands, peak, owners.filterKeys { it in apps }, height, observedExits)
}
