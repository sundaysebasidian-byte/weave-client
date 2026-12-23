package io.weave.client.core.vpn

/**
 * A stopped VPN service can outlive its shutdown, because Android keeps it bound until the old
 * tunnel is gone. A connection request that reaches it in that time must open it again: no
 * shutdown is left that would run a queued one.
 *
 * Changes are guarded by the service's lifecycle lock.
 */
internal class VpnStopState {
    @Volatile
    var requested = false
        private set
    private var finished = false

    fun request() {
        requested = true
        finished = false
    }

    /** The runtime is down. [restarting] continues in the same service with a queued start. */
    fun finish(restarting: Boolean) {
        requested = !restarting
        finished = !restarting
    }

    /** True when an explicit start found the service after a completed shutdown. */
    fun reopen(): Boolean {
        if (!finished) return false
        requested = false
        finished = false
        return true
    }

    /** Commands that arrive after the shutdown have no other owner to end the service again. */
    val idle: Boolean get() = !requested || finished
}
