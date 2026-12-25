package io.weave.client.core.control

/** Failures of one node since it last returned data, counted by the core from real connections. */
internal data class NodeFailure(
    val name: String, val failed: Long, val hosts: Int, val firstAt: Long, val lastAt: Long, val answeredAt: Long,
)

/** What apps' own connections say about the node in use. Nothing is ever probed for it. */
enum class ExitSignal {
    FINE,
    /** Something failed and nothing has come back since. */
    UNANSWERED,
    /** Several destinations failed in a row, just now. */
    SILENT,
    /** Recent failures across both the active exit and direct connections. */
    NETWORK_DOWN,
}

internal fun exitSignal(rows: List<NodeFailure>, name: String, now: Long): ExitSignal {
    val row = rows.firstOrNull { it.name == name && it.failed > 0 } ?: return ExitSignal.FINE
    // When direct connections fail as well, the phone's network is to blame.
    if (!row.silent(now)) return ExitSignal.UNANSWERED
    return if (rows.directUnavailable(now)) ExitSignal.NETWORK_DOWN else ExitSignal.SILENT
}

internal fun sustainedFailure(rows: List<NodeFailure>, name: String, now: Long): Boolean {
    if (exitSignal(rows, name, now) != ExitSignal.SILENT) return false
    return rows.any { it.name == name && it.failed >= NodeAlertPolicy.MIN_FAILED &&
        it.hosts >= NodeAlertPolicy.MIN_HOSTS && it.lastAt - it.firstAt >= NodeAlertPolicy.MIN_SPAN_MS &&
        now - it.lastAt in 0..NodeAlertPolicy.RECENT_MS && it.answeredAt <= it.firstAt }
}

private fun NodeFailure.silent(now: Long) =
    failed >= 3 && hosts >= 2 && now - lastAt in 0..NodeAlertPolicy.RECENT_MS

private fun List<NodeFailure>.directUnavailable(now: Long) = any { it.name == "DIRECT" && it.silent(now) }

/**
 * Decides when a failing node is worth a notification. One site being down must not look like a
 * broken node, and a phone without a working network must not blame any node.
 */
internal class NodeAlertPolicy {
    data class Decision(val alert: NodeFailure?, val recovered: Set<String>)

    private val sentAt = HashMap<String, Long>()
    private val shown = HashSet<String>()
    private var lastSent = 0L

    fun decide(rows: List<NodeFailure>, now: Long): Decision {
        val recovered = shown - rows.mapTo(hashSetOf()) { it.name }
        shown -= recovered
        sentAt.values.removeAll { now - it >= PER_NODE_MS || it > now }
        if (lastSent > now) lastSent = 0
        val networkDown = rows.directUnavailable(now)
        if (networkDown || now - lastSent < BETWEEN_MS) return Decision(null, recovered)
        val alert = rows.firstOrNull {
            it.name !in BUILT_IN && it.name !in sentAt && it.failed >= MIN_FAILED && it.hosts >= MIN_HOSTS &&
                it.lastAt - it.firstAt >= MIN_SPAN_MS && now - it.lastAt <= RECENT_MS
        }
        if (alert != null) {
            sentAt[alert.name] = now
            shown += alert.name
            lastSent = now
        }
        return Decision(alert, recovered)
    }

    companion object {
        const val MIN_FAILED = 5L
        const val MIN_HOSTS = 3
        const val MIN_SPAN_MS = 60_000L
        const val RECENT_MS = 120_000L
        const val BETWEEN_MS = 30 * 60_000L
        const val PER_NODE_MS = 6 * 3_600_000L
        private val BUILT_IN = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE")
    }
}
