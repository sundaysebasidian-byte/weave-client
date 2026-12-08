package io.weave.client.core.vpn

import io.weave.client.domain.ConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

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

    /** A waiting connection owns its service even between two recovery attempts. */
    fun awaitsRecovery(state: ConnectionState, hasLastRuntime: Boolean, stopping: Boolean): Boolean =
        state == ConnectionState.ERROR && hasLastRuntime && !stopping

    /** Keep the lifecycle reservation until native cleanup returns (or acknowledges cancellation). */
    suspend fun finishFailedAttempt(stop: suspend () -> Unit, finish: (publishError: Boolean) -> Unit) {
        val context = currentCoroutineContext()
        var cancelled = false
        try {
            stop()
        } catch (failure: CancellationException) {
            cancelled = true
            throw failure
        } catch (_: Exception) {
            // A native cleanup failure still leaves the retained runtime in ERROR.
        } finally {
            finish(!cancelled && context.isActive)
        }
    }

    fun retryDelays(): LongArray = retrySchedule.copyOf()
}

/** Coalesce reloads under the service lifecycle lock. Background refreshes carry no probe and
 * must not remove an already queued explicit selection. Only the consuming reload can use it. */
internal class DeferredRuntimeReload {
    var requested = false
        private set
    private var probe: String? = null

    /** A foreground notification may have been built since the admission check. Decide using
     * the current reservation/state, not the earlier CONNECTED snapshot. */
    fun canLaunchReload(state: ConnectionState, hasRuntime: Boolean, stopping: Boolean, busy: Boolean, selected: String?): Boolean {
        if (stopping) return false
        if (busy || NetworkRecoveryPolicy.awaitsRecovery(state, hasRuntime, stopping)) {
            request(selected)
            return false
        }
        return hasRuntime && state == ConnectionState.CONNECTED
    }

    fun request(selected: String? = null) {
        requested = true
        if (selected != null) probe = selected
    }
    fun takeProbe(): String? = probe.also { clear() }
    fun clear() { probe = null; requested = false }
}
