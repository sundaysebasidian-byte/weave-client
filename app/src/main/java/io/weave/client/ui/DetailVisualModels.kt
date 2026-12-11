package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.EvidenceRoute
import io.weave.client.core.diagnostics.evidenceRoute
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.RemoteRuleSet
import java.math.BigInteger
import java.util.PriorityQueue

/**
 * Pure summaries behind the tool-screen overviews. Every number is derived from data the screen
 * already holds; nothing here estimates, extrapolates or invents a value.
 */
internal enum class ConnectionRouteKind(val label: String) {
    DIRECT("直连"),
    REJECT("阻止"),
    UNKNOWN("未知"),
}

internal fun connectionRouteKind(connection: CoreConnection): ConnectionRouteKind {
    return when (evidenceRoute(connection.observedTerminal)) {
        EvidenceRoute.DIRECT -> ConnectionRouteKind.DIRECT
        EvidenceRoute.REJECT -> ConnectionRouteKind.REJECT
        EvidenceRoute.UNKNOWN -> ConnectionRouteKind.UNKNOWN
    }
}

/** Connection counts per route, in [ConnectionRouteKind] order, omitting empty kinds. */
internal fun connectionRouteCounts(connections: List<CoreConnection>): List<Pair<ConnectionRouteKind, Int>> {
    val counts = IntArray(ConnectionRouteKind.entries.size)
    for (connection in connections) counts[connectionRouteKind(connection).ordinal]++
    return ConnectionRouteKind.entries.mapNotNull { kind -> counts[kind.ordinal].takeIf { it > 0 }?.let { kind to it } }
}

internal data class TrafficLeader(val key: String, val label: String, val bytes: Long)

private class TrafficOwner(val key: String, val first: CoreConnection, var bytes: Long)
private val ownerOrder = compareByDescending<TrafficOwner> { it.bytes }.thenBy { it.key }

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
    val totals = HashMap<Any, TrafficOwner>()
    for (connection in connections) {
        if (!connection.hasMeasuredCounters) continue
        val bytes = saturatedSum(connection.uploadBytes, connection.downloadBytes)
        if (bytes <= 0L) continue
        // UID (Int) and process (String) cannot collide. Build the display key once per owner,
        // not once per live connection on every refresh.
        val ownerId: Any = if (connection.uid >= 0) connection.uid else connection.process
        val previous = totals[ownerId]
        if (previous == null) {
            val key = if (connection.uid >= 0) "uid:$ownerId" else "process:$ownerId"
            totals[ownerId] = TrafficOwner(key, connection, bytes)
        } else previous.bytes = saturatedSum(previous.bytes, bytes)
    }
    // The UI displays three owners. Rank all byte counts without sorting or formatting every owner.
    val winners = if (totals.size <= limit) totals.values else {
        val best = PriorityQueue(ownerOrder.reversed())
        for (owner in totals.values) {
            if (best.size < limit) best.add(owner)
            else if (ownerOrder.compare(owner, best.peek()) < 0) { best.remove(); best.add(owner) }
        }
        best
    }
    return winners.sortedWith(ownerOrder).map { TrafficLeader(it.key, label(it.first), it.bytes) }
}

/**
 * Throughput derived from two cumulative core totals. A total that moves backwards means the core
 * restarted its counters, so no rate is claimed for that interval.
 */
internal fun throughputPerSecond(previousBytes: Long, currentBytes: Long, elapsedMillis: Long): Long? {
    if (elapsedMillis <= 0L || previousBytes < 0L || currentBytes < previousBytes) return null
    val delta = currentBytes - previousBytes
    if (delta <= Long.MAX_VALUE / 1_000L) return delta * 1_000L / elapsedMillis
    // Saturate the final rate, not the intermediate numerator.
    return delta.toBigInteger().multiply(BigInteger.valueOf(1_000L)).divide(elapsedMillis.toBigInteger())
        .min(BigInteger.valueOf(Long.MAX_VALUE)).toLong()
}

internal data class ConnectionRateDisplay(
    val current: Pair<Long, Long>,
    val samples: List<Long>,
)

/** A gap invalidates both the displayed interval and the history that would connect across it. */
internal class ConnectionRateHistory {
    private var previous: Totals? = null
    private var display: ConnectionRateDisplay? = null

    fun reset() {
        previous = null
        display = null
    }

    fun record(upload: Long?, download: Long?, nowMillis: Long): ConnectionRateDisplay? {
        if (upload == null || download == null) {
            reset()
            return null
        }
        val old = previous
        previous = Totals(upload, download, nowMillis)
        if (old == null) return null
        val elapsed = nowMillis - old.millis
        // Two-second foreground polling: a long scheduling stall is a missing interval,
        // not a live reading. Keep this window aligned with the foreground traffic archive.
        if (elapsed !in 1..6_000) {
            display = null
            return null
        }
        val up = throughputPerSecond(old.upload, upload, elapsed)
        val down = throughputPerSecond(old.download, download, elapsed)
        display = if (up == null || down == null) null else ConnectionRateDisplay(
            up to down,
            display?.samples.orEmpty().appendBounded(saturatedSum(up, down), 30),
        )
        return display
    }

    private data class Totals(val upload: Long, val download: Long, val millis: Long)
}

/** Appends to a bounded history without growing past [capacity]. */
internal fun <T> List<T>.appendBounded(value: T, capacity: Int): List<T> {
    if (capacity <= 0) return emptyList()
    val kept = if (size >= capacity) subList(size - capacity + 1, size) else this
    return kept + value
}

/** Counts of the retained log rows per core level, in the order the level chips use. */
internal inline fun <T> logLevelCounts(rows: Iterable<T>, order: List<String>, levelOf: (T) -> String): List<Pair<String, Int>> {
    val counts = IntArray(order.size)
    for (row in rows) {
        val index = order.indexOf(levelOf(row))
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
