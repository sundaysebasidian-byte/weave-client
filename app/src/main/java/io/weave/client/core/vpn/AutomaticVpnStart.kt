package io.weave.client.core.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** Event-driven cold start. A network event racing the first TUN attempt must not be lost. */
internal class AutomaticVpnStart {
    private val changes = MutableStateFlow(0L)

    fun changed() { changes.update { it + 1 } }

    suspend fun <T : Any> await(
        current: () -> Boolean,
        hasNetwork: () -> Boolean,
        onWaiting: () -> Unit,
        maxOfflineMs: Long? = null,
        attempt: suspend () -> T?,
    ): T? {
        var announced = false
        var waitingSince: Long? = null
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
                val now = System.nanoTime()
                val start = waitingSince ?: now.also { waitingSince = it }
                val remaining = maxOfflineMs - (now - start) / 1_000_000
                if (withTimeoutOrNull(remaining) { awaitChange() } == null) {
                    if (!current()) return null
                    throw RuntimeFailureException(RuntimeFailure.UNDERLYING_NETWORK)
                }
            }
        }
        return null
    }
}
