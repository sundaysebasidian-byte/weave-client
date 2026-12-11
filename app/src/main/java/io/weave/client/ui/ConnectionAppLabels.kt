package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun connectionAppLabel(connection: CoreConnection, resolvedLabel: String?): String =
    resolvedLabel?.takeIf { it.isNotBlank() } ?: connection.process.ifBlank { uidLabel(connection.uid) }

private fun uidLabel(uid: Int): String = "UID $uid"

internal fun filterConnectionRows(
    connections: List<CoreConnection>,
    query: String,
    labels: Map<Int, String>,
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
    return connections.filterIndexed { index, connection ->
        if (index % 128 == 0) checkActive()
        if (folded.foundIn(connection.destination) || folded.foundIn(connection.rule)) return@filterIndexed true
        // Transport and every displayed hop are visible on the row, not just the rule.
        if (folded.foundIn(connection.network) || connection.chain.any(folded::foundIn)) return@filterIndexed true
        val resolvedLabel = labels[connection.uid]?.takeIf { it.isNotBlank() }
        if (resolvedLabel != null) {
            folded.foundIn(resolvedLabel) || folded.foundIn(connection.process)
        } else if (connection.process.isNotBlank()) {
            folded.foundIn(connection.process)
        } else {
            canMatchUid && folded.foundIn(uidLabel(connection.uid))
        }
    }
}

/** Resolve only the current screen's missing labels, away from the UI thread. */
internal suspend fun resolveConnectionAppLabels(
    connections: List<CoreConnection>,
    knownUids: Set<Int>,
    labelForUid: (Int) -> String,
): Map<Int, String> {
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
