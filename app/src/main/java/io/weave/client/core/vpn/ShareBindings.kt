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
    }.mapNotNull {
        it.hostAddress?.substringBefore('%')
    }.distinct().sortedWith(compareBy<String> { ':' in it }.thenBy { it }).take(8)
    return if (addresses.isEmpty()) null else HotspotBinding(name, addresses)
}

internal enum class HotspotState { CHECKING, UNSUPPORTED, UNAVAILABLE, OFF, WAITING_FOR_ADDRESS, READY }
internal data class HotspotObservation(val state: HotspotState, val binding: HotspotBinding? = null)

/** Read addresses of local adapters, never attached peers. If ownership cannot be proved, fail closed. */
internal fun observeHotspotBinding(
    interfaces: Set<String>, localAddresses: () -> Map<String, List<InetAddress>>,
): HotspotObservation {
    if (interfaces.isEmpty()) return HotspotObservation(HotspotState.OFF)
    val name = interfaces.singleOrNull()?.takeIf { it.isNotBlank() } ?: return HotspotObservation(HotspotState.UNAVAILABLE)
    return try {
        val addresses = localAddresses()
        val own = addresses[name] ?: return HotspotObservation(HotspotState.UNAVAILABLE)
        val binding = hotspotBinding(interfaces) { own } ?: return HotspotObservation(HotspotState.WAITING_FOR_ADDRESS)
        val competing = addresses.asSequence().filter { it.key != name }.flatMap { it.value.asSequence() }
            .mapNotNull { it.hostAddress?.substringBefore('%') }.toSet()
        if (binding.addresses.any { it in competing }) HotspotObservation(HotspotState.UNAVAILABLE)
        else HotspotObservation(HotspotState.READY, binding)
    } catch (_: SecurityException) {
        HotspotObservation(HotspotState.UNAVAILABLE)
    } catch (_: java.net.SocketException) {
        HotspotObservation(HotspotState.UNAVAILABLE)
    }
}

/** An encrypted-store failure, expiry or removal must never authorize retaining an old listener. */
internal fun shareGrantSnapshotAuthorized(installed: Set<String>, activeUsers: () -> Set<String>): Boolean =
    installed.isEmpty() || try { activeUsers().containsAll(installed) } catch (_: Exception) { false }
