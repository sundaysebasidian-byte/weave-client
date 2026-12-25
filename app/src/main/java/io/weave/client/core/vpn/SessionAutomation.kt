package io.weave.client.core.vpn

import io.weave.client.routing.RuleClock

internal fun restoredDeadline(deadline: Long, boot: Int, now: RuleClock): Long =
    if (boot >= 0 && boot == now.boot && deadline in 1..(now.elapsed + 86_400_000L)) deadline else 0L

internal fun ownsPause(paused: Boolean, stopped: Boolean, owner: Long, current: Long): Boolean =
    paused && !stopped && owner == current

/** A manual start can precede the first Wi-Fi identity callback. Only that physical
 * network may complete the match. A reload, DHCP refresh or temporary block is not a departure. */
internal class ManualWifiSession {
    private var handle: Long? = null
    private var identity: TrustedWifiId? = null

    @Synchronized fun connect(network: Long?, current: TrustedWifiId?) {
        handle = network
        identity = current.takeIf { network != null }
    }

    @Synchronized fun reset() = connect(null, null)

    @Synchronized fun policy(pin: TrustedWifiId?) {
        if (pin == null || (identity != null && pin != identity)) {
            reset()
        } else if (handle != null) {
            identity = pin
        }
    }

    @Synchronized fun observed(network: Long, id: TrustedWifiId?) {
        if (handle != network) return
        if (id == null || (identity != null && id != identity)) reset() else identity = id
    }

    @Synchronized fun keepsVpn(link: TrustedWifiLink): Boolean =
        handle == link.networkHandle && (identity == null || identity == link.id)
}

internal fun isManualConnect(action: String?, managed: Boolean, recovering: Boolean): Boolean =
    action == WeaveVpnService.ACTION_START && !managed && !recovering
