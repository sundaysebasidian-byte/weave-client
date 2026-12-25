package io.weave.client.core.vpn

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

internal fun NetworkCapabilities.needsSignIn() = hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
    hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) && hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)

internal fun allowPortalPause(connected: Boolean, managed: Boolean, alwaysOn: Boolean?, lockdown: Boolean?) =
    connected && !managed && alwaysOn == false && lockdown == false

/** Observe system validation only. Do not request a network, resolve a host or send a probe. */
internal fun ConnectivityManager.portalWifi() = callbackFlow<Network?> {
    val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
    val callback = object : ConnectivityManager.NetworkCallback() {
        private val portals = linkedSetOf<Network>()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.needsSignIn()) portals.add(network) else portals.remove(network)
            trySend(portals.firstOrNull())
        }

        override fun onLost(network: Network) {
            portals.remove(network)
            trySend(portals.firstOrNull())
        }
    }
    try {
        registerNetworkCallback(request, callback)
    } catch (_: RuntimeException) {
        trySend(null)
        close()
        return@callbackFlow
    }
    awaitClose {
        try { unregisterNetworkCallback(callback) } catch (_: IllegalArgumentException) { /* Already unregistered. */ }
    }
}.distinctUntilChanged()
