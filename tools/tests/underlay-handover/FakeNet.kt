package android.net

import java.net.InetAddress

data class Network(val networkHandle: Long)

class NetworkCapabilities(private val transport: Int, private val caps: Set<Int>) {
    fun hasCapability(cap: Int) = cap in caps
    fun hasTransport(id: Int) = id == transport
    companion object {
        const val NET_CAPABILITY_INTERNET = 12
        const val NET_CAPABILITY_NOT_RESTRICTED = 13
        const val NET_CAPABILITY_NOT_VPN = 15
        const val NET_CAPABILITY_VALIDATED = 16
        const val NET_CAPABILITY_CAPTIVE_PORTAL = 17
        const val NET_CAPABILITY_NOT_SUSPENDED = 21
        const val TRANSPORT_CELLULAR = 0
        const val TRANSPORT_WIFI = 1
        const val TRANSPORT_ETHERNET = 3
        const val TRANSPORT_VPN = 4
    }
}

class NetworkRequest {
    class Builder {
        fun addCapability(cap: Int) = apply { require(cap >= 0) }
        fun build() = NetworkRequest()
    }
}
class LinkProperties(val interfaceName: String, val mtu: Int = 1500,
    val linkAddresses: List<Any> = emptyList(), val routes: List<Any> = emptyList(),
    val dnsServers: List<InetAddress> = emptyList())

class ConnectivityManager {
    lateinit var callbacks: NetworkCallback
    var defaultCallback: NetworkCallback? = null
    var allowDefaultCallback = true
    fun registerDefaultNetworkCallback(callback: NetworkCallback) {
        if (!allowDefaultCallback) throw SecurityException("not available")
        check(defaultCallback == null)
        defaultCallback = callback
    }
    val snapshots = mutableMapOf<Network, NetworkCapabilities>()
    var activeNetwork: Network? = null
    val allNetworks get() = snapshots.keys.toTypedArray()
    var duringCapabilitiesRead: (() -> Unit)? = null
    fun getNetworkCapabilities(network: Network): NetworkCapabilities? {
        val result = snapshots[network]
        duringCapabilitiesRead?.let { duringCapabilitiesRead = null; it() }
        return result
    }
    fun registerNetworkCallback(@Suppress("UNUSED_PARAMETER") request: NetworkRequest, callback: NetworkCallback) {
        callbacks = callback
    }
    fun unregisterNetworkCallback(callback: NetworkCallback) {
        if (callback === defaultCallback) defaultCallback = null else check(callbacks === callback)
    }

    open class NetworkCallback {
        open fun onAvailable(network: Network) {}
        open fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {}
        open fun onLost(network: Network) {}
        open fun onLosing(network: Network, maxMsToLive: Int) {}
        open fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {}
        open fun onBlockedStatusChanged(network: Network, blocked: Boolean) {}
    }
}
