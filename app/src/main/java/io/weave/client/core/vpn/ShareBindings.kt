package io.weave.client.core.vpn

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

internal sealed interface ShareBinding {
    val addresses: List<String>
}

internal data class HotspotBinding(val interfaceName: String, override val addresses: List<String>) : ShareBinding

/** Only addresses of one OS-identified Wi-Fi tether interface. Never guess a gateway or query a peer. */
internal fun hotspotBinding(
    wifiInterfaces: Set<String>,
    addressesOf: (String) -> List<InetAddress>,
): HotspotBinding? {
    val name = wifiInterfaces.singleOrNull()?.takeIf { it.isNotBlank() } ?: return null
    val addresses = addressesOf(name).filter {
        (it is Inet4Address && it.isSiteLocalAddress) || (it is Inet6Address && it.address[0].toInt() and 0xfe == 0xfc)
    }.sortedBy { it !is Inet4Address }.mapNotNull {
        it.hostAddress?.substringBefore('%')
    }.distinct().take(8)
    return if (addresses.isEmpty()) null else HotspotBinding(name, addresses)
}
