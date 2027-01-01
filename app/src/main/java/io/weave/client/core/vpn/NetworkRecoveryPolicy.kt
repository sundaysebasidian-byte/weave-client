package io.weave.client.core.vpn

import kotlinx.coroutines.delay

/**
 * Small, deterministic recovery policy shared by the service and tests. Keeping the backoff
 * outside the service makes it harder for a future retry change to accidentally become a busy
 * loop while a radio is unavailable.
 */
internal object NetworkRecoveryPolicy {
    const val debounceMs: Long = 2_500L

    private val retrySchedule = longArrayOf(500L, 1_500L, 3_000L, 6_000L, 12_000L)

    // A prior sharing profile may contain expired grants or bind to an interface that has vanished.
    // Re-read those profiles on every recovery attempt. Failure must not fall back to stale listeners.
    inline fun <T> runtimeForRetry(previous: T, usesSharing: Boolean, current: () -> T): T =
        if (usesSharing) current() else previous

    enum class PathCheck { STALE, READY, UNKNOWN, RECONNECT }

    // A slow or unavailable management socket is not evidence of packet loss. Only a
    // confirmed missing system VPN route or an actual engine failure warrants replacement.
    fun beforeReplacement(
        current: () -> Boolean,
        engineFailed: Boolean,
        routePresent: () -> Boolean?,
    ): PathCheck {
        if (!current()) return PathCheck.STALE
        if (engineFailed) return PathCheck.RECONNECT
        val present = routePresent()
        if (!current()) return PathCheck.STALE
        return when (present) {
            true -> PathCheck.READY
            false -> PathCheck.RECONNECT
            null -> PathCheck.UNKNOWN
        }
    }

    // The service serializes handovers. Keep one descriptor through native restarts and
    // release it only once Android installs a successor or the session ends.
    class Handover<T : java.io.Closeable> : java.io.Closeable {
        @Volatile private var held: T? = null
        val hasRoute: Boolean get() = held != null
        suspend fun <R> takeOver(next: T, retireCore: suspend () -> Unit, duplicate: (T) -> R): R {
            val old = held
            held = next
            old?.let { runCatching { it.close() } }
            retireCore()
            return duplicate(next)
        }
        /** A failed descriptor close is not an installer acknowledgement. */
        @Throws(java.io.IOException::class)
        fun closeForUpdate() {
            held?.close()
            held = null
        }
        override fun close() {
            held?.let { runCatching { it.close() } }
            held = null
        }
    }

    // The system can briefly publish the physical default before reinstating the VPN.
    // A missing capability snapshot during that handover should not consume the retry
    // opportunity. Require two consecutive confirmed misses; never replace on ambiguity.
    suspend fun checkPath(
        current: () -> Boolean,
        routePresent: () -> Boolean?,
        awaitSecondRoute: suspend () -> Boolean = { false },
        settle: suspend (Long) -> Unit = { delay(it) },
    ): PathCheck {
        val window = RouteObservationWindow()
        var firstSample = true
        while (true) {
            settle(window.delayMillis())
            var decision = beforeReplacement(current, false, routePresent)
            if (firstSample && decision == PathCheck.READY && awaitSecondRoute()) {
                decision = beforeReplacement(current, false, routePresent)
            }
            if (decision == PathCheck.STALE || decision == PathCheck.READY) return decision
            firstSample = false
            when (window.record(decision == PathCheck.RECONNECT)) {
                RouteObservationWindow.Outcome.CHECK_AGAIN -> Unit
                RouteObservationWindow.Outcome.INCONCLUSIVE -> return PathCheck.UNKNOWN
                RouteObservationWindow.Outcome.RECONNECT -> return PathCheck.RECONNECT
            }
        }
    }

    fun retryDelays(): LongArray = retrySchedule.copyOf()

    // An outage may outlast the quick attempts. Giving up would leave the user without a connection
    // until they notice, so keep trying at a pace that costs next to nothing.
    private val patientSchedule = longArrayOf(30_000L, 60_000L, 120_000L, 300_000L)

    fun isPatient(attempt: Int) = attempt >= retrySchedule.size

    fun retryDelay(attempt: Int): Long =
        if (!isPatient(attempt)) retrySchedule[attempt]
        else patientSchedule[(attempt - retrySchedule.size).coerceAtMost(patientSchedule.lastIndex)]
}
