package io.weave.client.core.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** Event-driven cold start. A network event racing the first TUN attempt must not be lost. */
internal class AutomaticVpnStart {
    private val changes = MutableStateFlow(0L)

    fun changed() { changes.update { it + 1 } }

    suspend fun <T : Any> await(
        current: () -> Boolean,
        hasNetwork: () -> Boolean,
        onWaiting: () -> Unit,
        attempt: suspend () -> T?,
    ): T? {
        var announced = false
        while (current()) {
            val observed = changes.value
            if (hasNetwork()) {
                // A real attempt ends the previous wait. If this link disappears during setup
                // the next wait must be announced again; idle callbacks alone remain silent.
                announced = false
                attempt()?.let { return it }
            }
            if (!announced && current()) {
                announced = true
                onWaiting()
            }
            // Null means the eligible link disappeared before Builder.establish(). Only a
            // fresh network/command event can retry. Never spin or count radio loss as bad config.
            changes.first { it != observed || !current() }
        }
        return null
    }
}
