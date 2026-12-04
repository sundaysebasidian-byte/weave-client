package io.weave.client.core.vpn

import android.net.VpnService
import android.os.Build
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Read on demand: no timers, privileged settings access, or retained service instance. */
object SystemVpnProtection {
    @Volatile private var service = WeakReference<VpnService>(null)

    private val mutablePolicyChanges = MutableStateFlow(0L)
    internal val policyChanges = mutablePolicyChanges.asStateFlow()

    fun attach(value: VpnService) {
        service = WeakReference(value)
        changed()
    }

    fun detach(value: VpnService) {
        if (service.get() === value) {
            service.clear()
            changed()
        }
    }

    internal fun changed() { mutablePolicyChanges.update { it + 1 } }

    /** For :vpn shortcuts only. A legacy launch hint is not reported as an Android setting. */
    internal fun hasSystemManagedSession(): Boolean =
        (service.get() as? WeaveVpnService)?.hasSystemManagedSession() == true

    /** Authoritative only inside the active VPN service; the UI receives this over CoreIpc. */
    internal fun activeAlwaysOn(): Boolean? =
        if (Build.VERSION.SDK_INT >= 29) service.get()?.let { runCatching { it.isAlwaysOn }.getOrNull() } else null

    fun lockdownEnabled(): Boolean? {
        if (Build.VERSION.SDK_INT < 29) return null
        // In the UI process the service lives in `:vpn`; use the value it last reported.
        val current = service.get() ?: return io.weave.client.core.ipc.CoreClient.lockdownEnabled
        return runCatching { current.isAlwaysOn && current.isLockdownEnabled }.getOrNull()
    }
}
