package io.weave.client.core.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** Event-driven cold start. A network event racing the first TUN attempt must not be lost. */
internal class AutomaticVpnStart(
    private val settleMillis: Long = SETTLE_MS,
    private val elapsedNanos: () -> Long = System::nanoTime,
) {
    private val changes = MutableStateFlow(0L)

    fun changed() { changes.update { it + 1 } }

    /** Waits for the next attempt. A network change or the screen turning on ends a long wait early. */
    suspend fun pauseBeforeRetry(attempt: Int) {
        val wait = NetworkRecoveryPolicy.retryDelay(attempt)
        if (!NetworkRecoveryPolicy.isPatient(attempt)) return delay(wait)
        val observed = changes.value
        delay(settleMillis)
        withTimeoutOrNull(wait - settleMillis) { changes.first { it != observed } }
    }

    // A recreated sticky service can establish a TUN before Android publishes its route.
    // A radio gap belongs to await() above the retry loop, not to the broken-profile counter.
    suspend fun <T : Any> startOnStableRoute(
        automatic: Boolean,
        current: () -> Boolean,
        hasNetwork: () -> Boolean,
        stopPartial: suspend () -> Unit,
        launch: suspend () -> T,
    ): T? {
        val delays = NetworkRecoveryPolicy.retryDelays()
        var retry = 0
        while (current() && hasNetwork()) {
            try {
                return launch()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = RuntimeFailure.of(error)
                if (failure == RuntimeFailure.UNDERLYING_NETWORK) return null
                // Nobody is watching an automatic start, so a passing fault must not end it.
                if (!automatic || !failure.mayPass || retry == delays.size) throw error
                stopPartial()
                delay(delays[retry++])
            }
        }
        return null
    }

    suspend fun <T : Any> await(
        current: () -> Boolean,
        hasNetwork: () -> Boolean,
        onWaiting: () -> Unit,
        maxOfflineMs: Long? = null,
        attempt: suspend () -> T?,
    ): T? {
        var announced = false
        var offlineNanos = 0L
        while (current()) {
            val observed = changes.value
            if (hasNetwork()) attempt()?.let { return it }
            if (!announced && current()) {
                announced = true
                onWaiting()
            }
            // Null means the eligible link disappeared before Builder.establish(). Only a
            // fresh network/command event can retry. Never spin or count radio loss as bad config.
            suspend fun awaitChange() = changes.first { it != observed || !current() }
            if (maxOfflineMs == null) {
                awaitChange()
            } else {
                // Limit the offline wait only. Never cancel a running native launch on this timer.
                val budget = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(maxOfflineMs)
                val remainingNanos = budget - offlineNanos
                val remaining = if (remainingNanos <= 0) 0L else (remainingNanos - 1) / 1_000_000 + 1
                val beganWaiting = elapsedNanos()
                val changed = withTimeoutOrNull(remaining) { awaitChange() }
                val waited = (elapsedNanos() - beganWaiting).coerceAtLeast(0)
                offlineNanos = if (waited > Long.MAX_VALUE - offlineNanos) Long.MAX_VALUE else offlineNanos + waited
                if (changed == null) {
                    if (!current()) return null
                    throw RuntimeFailureException(RuntimeFailure.UNDERLYING_NETWORK)
                }
            }
        }
        return null
    }

    private companion object { const val SETTLE_MS = 3_000L }
}
