package io.weave.client.core.vpn

import io.weave.client.core.diagnostics.PrivacyConfiguration
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.RetainedConfiguration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VpnRuntimeSnapshot(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val message: String? = null,
    val revision: Long = 0,
    val pathStatus: NetworkPathStatus = NetworkPathStatus.INACTIVE,
    /**
     * UI process only, never sent over IPC: the state `:vpn` already had when the UI bound to it,
     * so [message] describes an earlier event rather than one the user just triggered.
     */
    val replayed: Boolean = false,
    val installedTunIpMode: Ipv6Mode? = null,
    /** Exact credentials configured on this runtime; not an assertion of network reachability. */
    val configuredGrantReceipts: Set<String> = emptySet(),
    /** System policy sampled from the live service; unknown on older Android or after unbinding. */
    val systemAlwaysOn: Boolean? = null,
    /** Positive ownership for app controls only; false also covers unknown or inactive sessions. */
    val systemManagedSession: Boolean = false,
    val retainedConfiguration: RetainedConfiguration? = null,
    val installedPrivacy: PrivacyConfiguration? = null,
    /** Wall-clock start of this session, kept through recoveries; 0 while there is none. */
    val connectedSince: Long = 0,
    val ruleStats: InstalledRuleStats? = null,
    val disconnectAt: Long = 0,
    val trustedPause: Boolean = false,
)

data class InstalledRuleStats(val startedElapsed: Long, val first: Int, val ids: List<String>, val revision: String)

internal fun VpnRuntimeSnapshot.isCurrentTun(revision: Long): Boolean =
    this.revision == revision && state == ConnectionState.CONNECTED &&
        (pathStatus == NetworkPathStatus.TUN_READY || pathStatus == NetworkPathStatus.VERIFIED)

internal fun VpnRuntimeSnapshot.appliedTunIpMode(): Ipv6Mode? = installedTunIpMode.takeIf { isCurrentTun(revision) }

/**
 * Runtime status bus. The copy in the `:vpn` process is authoritative; the UI process holds a
 * mirror fed by CoreClient and forwards reachability evidence back through
 * [reachabilityForwarder].
 */
object VpnRuntimeState {
    private val mutableSnapshot = MutableStateFlow(VpnRuntimeSnapshot())
    val snapshot = mutableSnapshot.asStateFlow()

    /** Set only in the UI process. */
    @Volatile var reachabilityForwarder: ((Long) -> Unit)? = null

    private val mutableExitName = MutableStateFlow<String?>(null)

    /**
     * `:vpn` only, never mirrored: the exit the core reports while connected, for the system
     * surfaces (tile, widget) that live in that process. Cleared whenever the tunnel is not up.
     */
    val exitName = mutableExitName.asStateFlow()
    private val mutableRates = MutableStateFlow<Pair<Long, Long>?>(null)
    internal val rates = mutableRates.asStateFlow()

    /** Apply a sample only to the connected revision that started the engine query. */
    @Synchronized fun exitChanged(revision: Long, name: String?, rates: Pair<Long, Long>? = null): Boolean {
        val current = mutableSnapshot.value
        if (current.state != ConnectionState.CONNECTED || current.revision != revision) return false
        mutableRates.value = rates
        mutableExitName.value = name?.takeIf(String::isNotBlank)
        return true
    }

    /** Replaces the UI-process mirror with the authoritative snapshot from `:vpn`. */
    @Synchronized fun mirror(value: VpnRuntimeSnapshot) {
        mutableSnapshot.value = value
    }

    fun update(state: ConnectionState, message: String? = null) = publish(state, message, waiting = false)

    // Publish the wait and its cancellable path together; neither process should see a
    // transient failure, or mistake an offline wait for a new tunnel attempt.
    internal fun waitingForNetwork(message: String) = publish(ConnectionState.CONNECTING, message, waiting = true)

    internal fun pauseForWifi(message: String) =
        publish(ConnectionState.CONNECTING, message, waiting = false, trustedPause = true)

    @Synchronized private fun publish(
        state: ConnectionState, message: String?, waiting: Boolean, trustedPause: Boolean = false,
    ) {
        val previous = mutableSnapshot.value
        val changed = state != previous.state || state == ConnectionState.CONNECTING
        mutableSnapshot.value = VpnRuntimeSnapshot(state, message,
            previous.revision + if (changed) 1 else 0,
            when (state) {
                ConnectionState.CONNECTED -> if (changed) NetworkPathStatus.TUN_READY else previous.pathStatus
                ConnectionState.CONNECTING -> when {
                    waiting -> NetworkPathStatus.WAITING_NETWORK
                    previous.state == ConnectionState.DISCONNECTED -> NetworkPathStatus.STARTING
                    else -> NetworkPathStatus.RECOVERING
                }
                else -> NetworkPathStatus.INACTIVE
            },
            configuredGrantReceipts = if (!changed && state == ConnectionState.CONNECTED) previous.configuredGrantReceipts else emptySet(),
            ruleStats = previous.ruleStats.takeIf { !changed && state == ConnectionState.CONNECTED },
            retainedConfiguration = previous.retainedConfiguration.takeIf { !changed && state == ConnectionState.CONNECTED },
            installedPrivacy = previous.installedPrivacy.takeIf { !changed && state == ConnectionState.CONNECTED },
            installedTunIpMode = previous.installedTunIpMode.takeIf { !changed && state == ConnectionState.CONNECTED },
            systemManagedSession = previous.systemManagedSession && state != ConnectionState.DISCONNECTED,
            trustedPause = trustedPause,
            connectedSince = if (state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING) previous.connectedSince else 0,
        )
        if (state != ConnectionState.CONNECTED) {
            mutableRates.value = null
            mutableExitName.value = null
        }
    }

    // A tunnel and its configuration are one observation. A collector must never see
    // TUN_READY before the network path, IP mode and grant receipts are known.
    @Synchronized internal fun tunnelConnected(
        message: String?,
        path: NetworkPathStatus,
        ipMode: Ipv6Mode,
        receipts: Set<String>,
        retainedConfiguration: RetainedConfiguration? = null,
        installedPrivacy: PrivacyConfiguration? = null,
        ruleStats: InstalledRuleStats? = null,
    ) {
        val previous = mutableSnapshot.value
        mutableSnapshot.value = VpnRuntimeSnapshot(
            state = ConnectionState.CONNECTED,
            message = message,
            revision = previous.revision + 1,
            pathStatus = path,
            installedTunIpMode = ipMode,
            configuredGrantReceipts = receipts,
            ruleStats = ruleStats,
            retainedConfiguration = retainedConfiguration,
            installedPrivacy = installedPrivacy?.takeIf { it.ipv6Mode == ipMode },
            systemManagedSession = previous.systemManagedSession,
            connectedSince = previous.connectedSince.takeIf { it > 0 } ?: System.currentTimeMillis(),
        )
    }

    @Synchronized internal fun reportInstalledTunIpMode(mode: Ipv6Mode?) {
        val current = mutableSnapshot.value
        val installed = mode.takeIf { current.state == ConnectionState.CONNECTED }
        mutableSnapshot.value = current.copy(
            installedTunIpMode = installed,
            installedPrivacy = current.installedPrivacy?.takeIf { it.ipv6Mode == installed },
        )
    }

    @Synchronized fun pathChanged(status: NetworkPathStatus) {
        val current = mutableSnapshot.value
        if (current.state != ConnectionState.CONNECTED) return
        mutableSnapshot.value = current.copy(
            revision = current.revision + 1,
            pathStatus = status,
            message = if (status == NetworkPathStatus.WAITING_NETWORK)
                "底层网络已断开，Weave 将在网络恢复后自动重连" else current.message,
        )
    }

    @Synchronized internal fun pathRestored(revision: Long): Boolean {
        val current = mutableSnapshot.value
        if (current.revision != revision || current.state != ConnectionState.CONNECTED ||
            current.pathStatus != NetworkPathStatus.RECOVERING) return false
        mutableSnapshot.value = current.copy(
            revision = revision + 1, pathStatus = NetworkPathStatus.TUN_READY, message = null,
        )
        return true
    }

    @Synchronized fun acceptsEvidence(revision: Long): Boolean = mutableSnapshot.value.isCurrentTun(revision)

    fun confirmReachable(revision: Long) {
        synchronized(this) {
            val current = mutableSnapshot.value
            if (!acceptsEvidence(revision)) return
            mutableSnapshot.value = current.copy(pathStatus = NetworkPathStatus.VERIFIED)
        }
        reachabilityForwarder?.invoke(revision)
    }
}
