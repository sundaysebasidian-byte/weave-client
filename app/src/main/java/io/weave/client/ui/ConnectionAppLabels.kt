package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Cache by UID, but verify each socket against the current installation before naming it. */
internal data class ConnectionLabel(val text: String, val installedAt: Instant?, val packageName: String? = null) {
    fun sameInstallation(name: String?, firstInstallTime: Long?): Boolean =
        !packageName.isNullOrBlank() && packageName == name && installedAt != null &&
            installedAt.toEpochMilli() == firstInstallTime

    fun appliesTo(row: CoreConnection): Boolean {
        val start = row.startedAtInstant ?: return false
        return installedAt != null && start >= installedAt
    }

    fun forRow(row: CoreConnection): String = if (appliesTo(row)) text else uidLabel(row.uid)
}

internal fun connectionAppLabel(
    connection: CoreConnection, resolvedLabel: ConnectionLabel?, unknown: String = "未知",
): String {
    if (connection.uid <= 0) return unknown
    return resolvedLabel?.forRow(connection) ?: connection.process.ifBlank { uidLabel(connection.uid) }
}

// A traffic bar aggregates all measured rows for a UID. A recent socket cannot vouch for older ones.
internal fun connectionLeaderLabel(
    first: CoreConnection, rows: List<CoreConnection>, labels: Map<Int, ConnectionLabel>, unknown: String = "未知",
): String {
    if (first.uid <= 0) return unknown
    val label = labels[first.uid] ?: return connectionAppLabel(first, null)
    val mixed = rows.any { row ->
        row.uid == first.uid && row.hasMeasuredCounters &&
            (row.downloadBytes > 0 || row.uploadBytes > 0) && !label.appliesTo(row)
    }
    return if (mixed) uidLabel(first.uid) else label.text
}

private fun uidLabel(uid: Int): String = "UID $uid"

internal fun filterConnectionRows(
    connections: List<CoreConnection>,
    query: String,
    labels: Map<Int, ConnectionLabel>,
    matchUnknown: Boolean = false,
    checkActive: () -> Unit = {},
): List<CoreConnection> {
    val needle = query.trim()
    if (needle.isEmpty()) return connections
    // Blank process names fall back to "UID n". Most typed searches cannot match that label,
    // and should not format it for every row in every poll.
    val canMatchUid = needle.all { c ->
        c in '0'..'9' || c == '-' || c == ' ' ||
            c.equals('U', ignoreCase = true) || c.equals('I', ignoreCase = true) || c.equals('D', ignoreCase = true)
    }
    val folded = CaseFoldNeedle(needle)
    var uidCache: UidSearchMatches? = null
    fun matchesUid(uid: Int): Boolean {
        if (!canMatchUid) return false
        if (connections.size <= LIVE_SEARCH_ASYNC_THRESHOLD) return folded.foundIn(uidLabel(uid))
        val cache = uidCache ?: UidSearchMatches(folded).also { uidCache = it }
        return cache.matches(uid)
    }
    return connections.filterIndexed { index, connection ->
        if (index % 128 == 0) checkActive()
        if (folded.foundIn(connection.destination) || folded.foundIn(connection.rule)) return@filterIndexed true
        if (connection.uid <= 0 && matchUnknown) return@filterIndexed true
        val resolvedLabel = labels[connection.uid]
        if (resolvedLabel != null) {
            (if (resolvedLabel.appliesTo(connection)) folded.foundIn(resolvedLabel.text)
            else matchesUid(connection.uid)) || folded.foundIn(connection.process)
        } else if (connection.process.isNotBlank()) {
            folded.foundIn(connection.process)
        } else {
            matchesUid(connection.uid)
        }
    }
}

// Direct-mapped, query-local cache. Verify the complete signed UID on every slot hit;
// collisions replace a result, never create a match. Fixed memory even for all-unique UIDs.
private class UidSearchMatches(private val needle: CaseFoldNeedle) {
    private val keys = IntArray(64)
    private var seen = 0L
    private var matched = 0L

    fun matches(uid: Int): Boolean {
        val slot = uid and 63
        val bit = 1L shl slot
        if (seen and bit != 0L && keys[slot] == uid) return matched and bit != 0L
        val found = needle.foundIn(uidLabel(uid))
        keys[slot] = uid
        seen = seen or bit
        matched = if (found) matched or bit else matched and bit.inv()
        return found
    }
}

internal const val LIVE_SEARCH_ASYNC_THRESHOLD = 128

/** Prepared off the UI thread for the exact snapshot, app names and query being published. */
internal class ConnectionMatches private constructor(
    private val rows: List<CoreConnection>,
    private val term: String,
    private val labels: Map<Int, ConnectionLabel>,
    private val matches: List<CoreConnection>,
    private val options: SocketOptions,
) {
    fun forDisplay(
        current: List<CoreConnection>, query: String, names: Map<Int, ConnectionLabel>,
        currentOptions: SocketOptions = SocketOptions(),
    ): List<CoreConnection>? = matches.takeIf { current === rows && query == term && names === labels && currentOptions == options }

    companion object {
        suspend fun prepare(
            rows: List<CoreConnection>, term: String, labels: Map<Int, ConnectionLabel>,
            options: SocketOptions = SocketOptions(),
        ): ConnectionMatches? {
            if ((term.isEmpty() && options == SocketOptions()) ||
                (rows.size <= LIVE_SEARCH_ASYNC_THRESHOLD && options.order == SocketOrder.DEFAULT)) return null
            return withContext(Dispatchers.Default) {
                ConnectionMatches(rows, term, labels, options.project(rows, term, labels) { ensureActive() }, options)
            }
        }
    }
}

/** Resolve only the current screen's missing labels, away from the UI thread. */
internal suspend fun <T> resolveConnectionAppLabels(
    connections: List<CoreConnection>,
    knownUids: Set<Int>,
    labelForUid: (Int) -> T,
): Map<Int, T> {
    // Materialize the delta before crossing dispatchers: knownUids can be Compose-backed.
    var missing: LinkedHashSet<Int>? = null
    for (connection in connections) {
        val uid = connection.uid
        if (uid > 0 && uid !in knownUids) {
            val delta = missing ?: linkedSetOf<Int>().also { missing = it }
            delta.add(uid)
        }
    }
    val delta = missing ?: return emptyMap()
    return withContext(Dispatchers.IO) {
        delta.associateWith { uid ->
            ensureActive()
            labelForUid(uid)
        }
    }
}
