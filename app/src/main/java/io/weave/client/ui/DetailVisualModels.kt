package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.EvidenceRoute
import io.weave.client.core.diagnostics.evidenceRoute
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.RemoteRuleSet

/**
 * Pure summaries behind the tool-screen overviews. Every number is derived from data the screen
 * already holds; nothing here estimates, extrapolates or invents a value.
 */
internal enum class ConnectionRouteKind(val label: String) {
    PROXY("代理"),
    DIRECT("直连"),
    REJECT("阻止"),
    UNKNOWN("未知"),
}

internal fun connectionRouteKind(connection: CoreConnection): ConnectionRouteKind {
    val terminal = connection.observedTerminal ?: connection.chain.firstOrNull()
    if (terminal.isNullOrBlank()) return ConnectionRouteKind.UNKNOWN
    return when (evidenceRoute(terminal)) {
        EvidenceRoute.DIRECT -> ConnectionRouteKind.DIRECT
        EvidenceRoute.REJECT -> ConnectionRouteKind.REJECT
        EvidenceRoute.UNKNOWN -> ConnectionRouteKind.PROXY
    }
}

/** Connection counts per route, in [ConnectionRouteKind] order, omitting empty kinds. */
internal fun connectionRouteCounts(connections: List<CoreConnection>): List<Pair<ConnectionRouteKind, Int>> {
    val counts = IntArray(ConnectionRouteKind.entries.size)
    for (connection in connections) counts[connectionRouteKind(connection).ordinal]++
    return ConnectionRouteKind.entries.mapNotNull { kind -> counts[kind.ordinal].takeIf { it > 0 }?.let { kind to it } }
}

internal data class TrafficLeader(val key: String, val label: String, val bytes: Long)

/**
 * The heaviest owners of the visible connections, by measured upload + download. Rows without
 * measured bytes are skipped so an idle list draws no bars instead of equal-looking zero bars.
 */
internal fun connectionTrafficLeaders(
    connections: List<CoreConnection>,
    label: (CoreConnection) -> String,
    limit: Int = 3,
): List<TrafficLeader> {
    if (limit <= 0) return emptyList()
    val totals = LinkedHashMap<String, TrafficLeader>()
    for (connection in connections) {
        val bytes = saturatedSum(connection.uploadBytes, connection.downloadBytes)
        if (bytes <= 0L) continue
        val key = if (connection.uid >= 0) "uid:${connection.uid}" else "process:${connection.process}"
        val previous = totals[key]
        totals[key] = if (previous == null) {
            TrafficLeader(key, label(connection), bytes)
        } else {
            previous.copy(bytes = saturatedSum(previous.bytes, bytes))
        }
    }
    return totals.values.sortedWith(compareByDescending<TrafficLeader> { it.bytes }.thenBy { it.key }).take(limit)
}

/**
 * Throughput derived from two cumulative core totals. A total that moves backwards means the core
 * restarted its counters, so no rate is claimed for that interval.
 */
internal fun throughputPerSecond(previousBytes: Long, currentBytes: Long, elapsedMillis: Long): Long? {
    if (elapsedMillis <= 0L || currentBytes < previousBytes) return null
    val delta = currentBytes - previousBytes
    return if (delta > Long.MAX_VALUE / 1_000L) Long.MAX_VALUE / elapsedMillis else delta * 1_000L / elapsedMillis
}

/** Appends to a bounded history without growing past [capacity]. */
internal fun <T> List<T>.appendBounded(value: T, capacity: Int): List<T> {
    if (capacity <= 0) return emptyList()
    val kept = if (size >= capacity) subList(size - capacity + 1, size) else this
    return kept + value
}

/** Counts of the retained log rows per core level, in the order the level chips use. */
internal fun logLevelCounts(levels: Iterable<String>, order: List<String>): List<Pair<String, Int>> {
    val counts = IntArray(order.size)
    for (level in levels) {
        val index = order.indexOf(level)
        if (index >= 0) counts[index]++
    }
    return order.indices.mapNotNull { index -> counts[index].takeIf { it > 0 }?.let { order[index] to it } }
}

/**
 * A passphrase gauge from 0 to 4. It reflects only length and character variety; it never claims
 * that a passphrase is safe, and the export rule (minimum length) is enforced elsewhere.
 */
internal fun passphraseStrength(passphrase: CharSequence, minimumLength: Int): Int {
    if (passphrase.length < minimumLength) return if (passphrase.isEmpty()) 0 else 1
    var classes = 0
    if (passphrase.any(Char::isLowerCase)) classes++
    if (passphrase.any(Char::isUpperCase)) classes++
    if (passphrase.any(Char::isDigit)) classes++
    if (passphrase.any { !it.isLetterOrDigit() }) classes++
    var score = 2
    if (passphrase.length >= minimumLength + 4 && classes >= 2) score++
    if (passphrase.length >= minimumLength + 8 && classes >= 3) score++
    return score
}

/** Entries of the enabled rule sets per action, in [LocalRuleAction] order, omitting empty actions. */
internal fun ruleSetActionEntries(sets: List<RemoteRuleSet>): List<Pair<LocalRuleAction, Long>> {
    val totals = LongArray(LocalRuleAction.entries.size)
    for (set in sets) {
        if (!set.enabled || set.entryCount <= 0) continue
        totals[set.action.ordinal] = saturatedSum(totals[set.action.ordinal], set.entryCount.toLong())
    }
    return LocalRuleAction.entries.mapNotNull { action -> totals[action.ordinal].takeIf { it > 0L }?.let { action to it } }
}

private fun saturatedSum(a: Long, b: Long): Long = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
