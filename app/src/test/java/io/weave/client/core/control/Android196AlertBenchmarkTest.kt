package io.weave.client.core.control

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

class Android196AlertBenchmarkTest {
    @Test fun idleNotificationPollNoShownNodes() {
        val now = 1_800_000_000_000L
        val healthy = List(4096) { NodeFailure("node-$it", 0L, 0, 0, 0, 0) }
        val previous = PriorAlertPolicy()
        val current = NodeAlertPolicy()
        val times = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        repeat(60) { pass ->
            for (version in if (pass % 2 == 0) listOf(0, 1) else listOf(1, 0)) {
                val duration = measureNanoTime {
                    if (version == 0) {
                        val result = previous.decide(healthy, now)
                        assertEquals(null, result.alert)
                        assertEquals(emptySet<String>(), result.recovered)
                    } else {
                        val result = current.decide(healthy, now,
                            recover = { check(it.isEmpty()) },
                            deliver = { error("idle alert unexpectedly offered") })
                        assertEquals(null, result.alert)
                        assertEquals(emptySet<String>(), result.recovered)
                    }
                }
                if (pass >= 20) times[version].add(duration)
            }
        }
        println("BUILD196 4096 idle alert rows prior/current median ns = ${times.map { it.sorted()[20] }}")
    }
}

private fun NodeFailure.silent(now: Long) =
    failed >= 3 && hosts >= 2 && now - lastAt in 0..PriorAlertPolicy.RECENT_MS

private fun List<NodeFailure>.directUnavailable(now: Long) = any { it.name == "DIRECT" && it.silent(now) }

/**
 * Decides when a failing node is worth a notification. One site being down must not look like a
 * broken node, and a phone without a working network must not blame any node.
 */
internal class PriorAlertPolicy {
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
