package io.weave.client.core.vpn

/**
 * Older Android has no public Always-on query. A positive system start identifies only this live
 * service's owner, not the Android setting. A null sticky restart therefore proves nothing.
 */
internal class VpnStartOwnership {
    @Volatile private var systemStarted = false

    fun observeStart(explicitSystemStart: Boolean) {
        if (explicitSystemStart) systemStarted = true
    }

    fun clear() { systemStarted = false }

    fun isSystemManaged(platformAlwaysOn: Boolean?): Boolean = platformAlwaysOn ?: systemStarted
}
