package io.weave.client.core.vpn

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities as C

fun main() {
    val cm = ConnectivityManager()
    var hints = 0
    val owners = mutableListOf<Network>()
    val monitor = UnderlyingNetworkMonitor(cm, { owners += it.first() }, {}, onBackupAvailable = { hints++ })
    monitor.start()
    val wifi = Network(100); val cell = Network(150)
    fun available(network: Network, transport: Int) {
        val caps = C(transport, setOf(C.NET_CAPABILITY_INTERNET, C.NET_CAPABILITY_NOT_VPN,
            C.NET_CAPABILITY_NOT_RESTRICTED, C.NET_CAPABILITY_NOT_SUSPENDED, C.NET_CAPABILITY_VALIDATED))
        cm.snapshots[network] = caps
        cm.callbacks.onCapabilitiesChanged(network, caps)
    }
    available(wifi, C.TRANSPORT_WIFI); check(hints == 0)
    available(cell, C.TRANSPORT_CELLULAR); available(cell, C.TRANSPORT_CELLULAR)
    check(hints == 1 && owners == listOf(wifi))
    cm.callbacks.onLost(cell); check(hints == 1)
    available(cell, C.TRANSPORT_CELLULAR); check(hints == 2 && owners == listOf(wifi))
    monitor.stop()
    println("PASS new backup gives one distinct recovery hint, not a primary change")
}
