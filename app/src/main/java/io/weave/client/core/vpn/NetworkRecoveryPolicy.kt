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

    // Owned by one recovery worker only. Android deactivates the old VPN once the replacement
    // is established. Retain the replacement through native startup and its retries; a failed
    // core must not release the only descriptor between attempts.
    class Handover<T : java.io.Closeable> : java.io.Closeable {
        private var held: T? = null
        suspend fun <R> takeOver(next: T, retireCore: suspend () -> Unit, duplicate: (T) -> R): R {
            val old = held
            held = next
            old?.let { runCatching { it.close() } }
            retireCore()
            return duplicate(next)
        }
        override fun close() {
            held?.let { runCatching { it.close() } }
            held = null
        }
    }

    // The system can briefly publish the physical default before reinstating the VPN.
    // Check twice before rebuilding; never let a late reply replace a newer session.
    suspend fun checkPath(
        current: () -> Boolean,
        routePresent: () -> Boolean?,
        settle: suspend (Long) -> Unit = { delay(it) },
    ): PathCheck {
        var misses = 0
        for (index in 0..1) {
            settle(retrySchedule[index])
            when (val decision = beforeReplacement(current, false, routePresent)) {
                PathCheck.UNKNOWN -> Unit
                PathCheck.RECONNECT -> misses++
                else -> return decision
            }
        }
        return if (misses == 2) PathCheck.RECONNECT else PathCheck.UNKNOWN
    }

    fun retryDelays(): LongArray = retrySchedule.copyOf()
}
