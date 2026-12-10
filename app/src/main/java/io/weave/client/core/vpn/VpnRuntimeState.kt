package io.weave.client.core.vpn

import io.weave.client.domain.ConnectionState
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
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
)

internal fun VpnRuntimeSnapshot.isCurrentTun(revision: Long): Boolean =
    this.revision == revision && state == ConnectionState.CONNECTED &&
        (pathStatus == NetworkPathStatus.TUN_READY || pathStatus == NetworkPathStatus.VERIFIED)

internal fun VpnRuntimeSnapshot.appliedTunIpMode(): Ipv6Mode? = installedTunIpMode.takeIf { isCurrentTun(revision) }

internal enum class ShortcutStatus(val source: String) {
    OFF("未连接"), STARTING("正在连接"), CONNECTED("已连接"), WAITING("等待网络"), RECOVERING("正在恢复"), FAILED("连接未建立"),
}

/** The widget uses app copy; the tile uses Android resources for every supported locale. */
internal fun VpnRuntimeSnapshot.shortcutStatus(): ShortcutStatus = when (state) {
    ConnectionState.ERROR -> ShortcutStatus.FAILED
    ConnectionState.DISCONNECTED -> ShortcutStatus.OFF
    ConnectionState.CONNECTING, ConnectionState.CONNECTED -> when (pathStatus) {
        NetworkPathStatus.WAITING_NETWORK -> ShortcutStatus.WAITING
        NetworkPathStatus.RECOVERING -> ShortcutStatus.RECOVERING
        else -> if (state == ConnectionState.CONNECTED) ShortcutStatus.CONNECTED else ShortcutStatus.STARTING
    }
}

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

    /** Apply a sample only to the connected revision that started the engine query. */
    @Synchronized fun exitChanged(revision: Long, name: String?): Boolean {
        val current = mutableSnapshot.value
        if (!current.isCurrentTun(revision)) return false
        mutableExitName.value = name?.takeIf(String::isNotBlank)
        return true
    }

    /** Replaces the UI-process mirror with the authoritative snapshot from `:vpn`. */
    @Synchronized fun mirror(value: VpnRuntimeSnapshot) {
        mutableSnapshot.value = value
    }

    @Synchronized fun update(state: ConnectionState, message: String? = null) {
        val previous = mutableSnapshot.value
        val changed = state != previous.state || state == ConnectionState.CONNECTING
        mutableSnapshot.value = VpnRuntimeSnapshot(state, message,
            previous.revision + if (changed) 1 else 0,
            when (state) {
                ConnectionState.CONNECTED -> if (changed) NetworkPathStatus.TUN_READY else previous.pathStatus
                ConnectionState.CONNECTING -> if (previous.state == ConnectionState.DISCONNECTED) NetworkPathStatus.STARTING else NetworkPathStatus.RECOVERING
                else -> NetworkPathStatus.INACTIVE
            },
            configuredGrantReceipts = if (!changed && state == ConnectionState.CONNECTED) previous.configuredGrantReceipts else emptySet(),
            installedTunIpMode = previous.installedTunIpMode.takeIf { !changed && state == ConnectionState.CONNECTED },
            systemManagedSession = previous.systemManagedSession && state != ConnectionState.DISCONNECTED,
        )
        if (state != ConnectionState.CONNECTED) mutableExitName.value = null
    }

    /** An installed tunnel is one observation. Never publish a briefly online, empty profile first. */
    @Synchronized internal fun installedRuntime(
        message: String?, hasUpstream: Boolean, mode: Ipv6Mode, grantReceipts: Set<String>,
    ) {
        val current = mutableSnapshot.value
        mutableExitName.value = null
        mutableSnapshot.value = VpnRuntimeSnapshot(
            state = ConnectionState.CONNECTED, revision = current.revision + 1, message = message,
            pathStatus = if (hasUpstream) NetworkPathStatus.TUN_READY else NetworkPathStatus.WAITING_NETWORK,
            installedTunIpMode = mode, configuredGrantReceipts = grantReceipts,
            systemManagedSession = current.systemManagedSession,
        )
    }

    @Synchronized internal fun waitingForStartupNetwork(message: String) {
        val current = mutableSnapshot.value
        if (current.state != ConnectionState.CONNECTING) return
        mutableSnapshot.value = current.copy(pathStatus = NetworkPathStatus.WAITING_NETWORK, message = message)
    }

    @Synchronized internal fun resumeStartupAttempt(): Boolean {
        val current = mutableSnapshot.value
        if (current.state != ConnectionState.CONNECTING || current.pathStatus != NetworkPathStatus.WAITING_NETWORK) return false
        mutableSnapshot.value = current.copy(pathStatus = NetworkPathStatus.STARTING, message = null)
        return true
    }

    /** The service can be destroyed by Android without an explicit stop. Keep genuine errors readable. */
    @Synchronized internal fun serviceDestroyed() {
        when (mutableSnapshot.value.state) {
            ConnectionState.CONNECTED, ConnectionState.CONNECTING -> update(ConnectionState.DISCONNECTED)
            else -> Unit
        }
    }

    @Synchronized internal fun reportInstalledTunIpMode(mode: Ipv6Mode?) {
        val current = mutableSnapshot.value
        mutableSnapshot.value = current.copy(installedTunIpMode = mode.takeIf { current.state == ConnectionState.CONNECTED })
    }

    /** A physical-network callback can outlive the connected state that scheduled it. */
    @Synchronized internal fun upstreamChanged(available: Boolean) {
        val current = mutableSnapshot.value
        if (current.state != ConnectionState.CONNECTED) return
        mutableExitName.value = null
        mutableSnapshot.value = current.copy(
            revision = current.revision + 1,
            pathStatus = if (available) NetworkPathStatus.TUN_READY else NetworkPathStatus.WAITING_NETWORK,
            message = if (available) current.message.takeUnless { it == UPSTREAM_LOST_MESSAGE } else UPSTREAM_LOST_MESSAGE,
        )
    }

    private const val UPSTREAM_LOST_MESSAGE = "底层网络已断开，Weave 将在网络恢复后自动重连"

    @Synchronized fun pathChanged(status: NetworkPathStatus) {
        val current = mutableSnapshot.value
        if (current.state != ConnectionState.CONNECTED) return
        mutableExitName.value = null
        mutableSnapshot.value = current.copy(revision = current.revision + 1, pathStatus = status)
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
