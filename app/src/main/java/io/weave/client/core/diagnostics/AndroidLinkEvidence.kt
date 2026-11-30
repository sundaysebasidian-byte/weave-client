package io.weave.client.core.diagnostics

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.Inet6Address

/** OS snapshot only. No sockets, DNS lookups, address strings or logs. */
internal sealed interface AndroidLinkEvidence {
    data object NoDefault : AndroidLinkEvidence
    data object Unavailable : AndroidLinkEvidence
    data class Available(
        val validatedByAndroid: Boolean?,
        val vpnTransport: Boolean?,
        val ipv4Address: Boolean?,
        val ipv6Address: Boolean?,
        val dnsServerCount: Int?,
    ) : AndroidLinkEvidence
}

internal fun readAndroidLinkEvidence(manager: ConnectivityManager?): AndroidLinkEvidence {
    if (manager == null) return AndroidLinkEvidence.Unavailable
    return readDefaultLinkSnapshot({ manager.activeNetwork }) { network ->
        val caps = manager.getNetworkCapabilities(network)
        val link = manager.getLinkProperties(network)
        if (caps == null && link == null) return@readDefaultLinkSnapshot null
        AndroidLinkEvidence.Available(
            validatedByAndroid = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            vpnTransport = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            ipv4Address = link?.linkAddresses?.any { it.address is Inet4Address },
            ipv6Address = link?.linkAddresses?.any { it.address is Inet6Address },
            dnsServerCount = link?.dnsServers?.size,
        )
    }
}

/** 'No default exposed to this app' is not proof of no physical network. */
internal fun <N : Any> readDefaultLinkSnapshot(
    active: () -> N?,
    read: (N) -> AndroidLinkEvidence.Available?,
): AndroidLinkEvidence = try {
    val initial = active()
    if (initial == null) AndroidLinkEvidence.NoDefault else {
        val evidence = read(initial)
        if (active() == initial && evidence != null) evidence else AndroidLinkEvidence.Unavailable
    }
} catch (_: SecurityException) {
    AndroidLinkEvidence.Unavailable
}
