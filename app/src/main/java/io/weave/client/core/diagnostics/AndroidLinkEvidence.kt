package io.weave.client.core.diagnostics

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.Build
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
        val captivePortal: Boolean? = null,
        val privateDnsActive: Boolean? = null,
    ) : AndroidLinkEvidence
}

internal fun readAndroidLinkEvidence(manager: ConnectivityManager?): AndroidLinkEvidence {
    if (manager == null) return AndroidLinkEvidence.Unavailable
    return readDefaultLinkSnapshot({ manager.activeNetwork }) { network ->
        describeAndroidLink(manager.getNetworkCapabilities(network), manager.getLinkProperties(network))
    }
}

/** A portal flag is a system observation; false is not proof of unrestricted access. */
internal fun describeAndroidLink(
    caps: NetworkCapabilities?,
    link: LinkProperties?,
    sdk: Int = Build.VERSION.SDK_INT,
): AndroidLinkEvidence.Available? {
    if (caps == null && link == null) return null
    return AndroidLinkEvidence.Available(
        validatedByAndroid = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        vpnTransport = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
        ipv4Address = link?.linkAddresses?.any { it.address is Inet4Address },
        ipv6Address = link?.linkAddresses?.any { it.address is Inet6Address },
        dnsServerCount = link?.dnsServers?.size,
        captivePortal = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
        privateDnsActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && sdk >= Build.VERSION_CODES.P) {
            link?.isPrivateDnsActive
        } else null,
    )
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
