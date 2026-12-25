package io.weave.client.core.vpn

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Build
import java.util.Locale

internal data class TrustedWifiId(val ssid: String, val bssid: String, val security: Int) {
    companion object {
        private val bssidFormat = Regex("[0-9a-f]{2}(:[0-9a-f]{2}){5}")

        private val excludedBssids = setOf("00:00:00:00:00:00", "02:00:00:00:00:00", "ff:ff:ff:ff:ff:ff")
        private val authenticatedSecurity = setOf(
            WifiInfo.SECURITY_TYPE_PSK, WifiInfo.SECURITY_TYPE_SAE, WifiInfo.SECURITY_TYPE_EAP,
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE, WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT,
        )

        @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
        fun passwordless(security: Int?): Boolean =
            security == WifiInfo.SECURITY_TYPE_OPEN || security == WifiInfo.SECURITY_TYPE_OWE

        fun from(ssid: String?, bssid: String?, security: Int): TrustedWifiId? {
            val name = ssid?.removeSurrounding("\"") ?: return null
            val address = bssid?.lowercase(Locale.ROOT) ?: return null
            if (name.isBlank() || name.length > 128 || name.any(Char::isISOControl) ||
                name.equals("<unknown ssid>", ignoreCase = true) ||
                !bssidFormat.matches(address) || address in excludedBssids ||
                security !in authenticatedSecurity
            ) return null
            return TrustedWifiId(name, address, security)
        }
    }
}

internal data class TrustedWifiLink(
    val id: TrustedWifiId,
    val networkHandle: Long,
    override val addresses: List<String>,
) : ShareBinding

internal fun trustedShareLink(
    configured: TrustedWifiId?,
    links: List<TrustedWifiLink>,
): TrustedWifiLink? = configured?.let { id -> links.singleOrNull { it.id == id && it.addresses.isNotEmpty() } }

internal class TrustedWifiWatcher(
    private val manager: ConnectivityManager,
    private val onPasswordless: (Boolean) -> Unit = {},
    private val onIdentity: (Long, TrustedWifiId?) -> Unit = { _, _ -> },
    private val onChanged: (List<TrustedWifiLink>) -> Unit,
) : AutoCloseable {
    private data class Observation(
        val id: TrustedWifiId? = null,
        val addresses: List<String> = emptyList(),
        val unrestricted: Boolean? = null,
        val passwordless: Boolean = false,
    )

    private val lock = Any()
    private val observed = mutableMapOf<Network, Observation>()
    private var listener: ConnectivityManager.NetworkCallback? = null
    private var published: List<TrustedWifiLink> = emptyList()
    private var passwordless = false

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        synchronized(lock) {
            if (listener != null) return
            val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                    update(network) {
                        val wifi = capabilities.transportInfo as? WifiInfo
                        val identity = wifi?.takeIf { it.networkId >= 0 }
                            ?.let { TrustedWifiId.from(it.ssid, it.bssid, it.currentSecurityType) }
                        if (identity != null || TrustedWifiId.passwordless(wifi?.currentSecurityType)) {
                            onIdentity(network.networkHandle, identity)
                        }
                        val id = identity?.takeUnless { capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) }
                        it.copy(id = id, passwordless = TrustedWifiId.passwordless(wifi?.currentSecurityType))
                    }

                override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) =
                    update(network) {
                        it.copy(addresses = properties.linkAddresses.asSequence()
                            .map { entry -> entry.address }
                            .filter(LanProxyAddresses::displayable)
                            .mapNotNull { address -> address.hostAddress }
                            .distinct().sorted().take(8).toList())
                    }

                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) =
                    update(network) { it.copy(unrestricted = !blocked) }

                override fun onLost(network: Network) = update(network) {
                    onIdentity(network.networkHandle, null)
                    null
                }

                private fun update(network: Network, transform: (Observation) -> Observation?) {
                    synchronized(lock) {
                        if (listener !== this) return
                        val entry = transform(observed[network] ?: Observation())
                        if (entry == null) observed.remove(network) else observed[network] = entry
                        val next = observed.mapNotNull { (key, value) ->
                            val id = value.id ?: return@mapNotNull null
                            if (value.unrestricted != true || value.addresses.isEmpty()) return@mapNotNull null
                            TrustedWifiLink(id, key.networkHandle, value.addresses)
                        }.sortedBy(TrustedWifiLink::networkHandle)
                        // An open network and a missing identity both produce an empty list.
                        val open = observed.values.singleOrNull()?.passwordless == true
                        if (open != passwordless) {
                            passwordless = open
                            onPasswordless(open)
                        }
                        if (next != published) {
                            published = next
                            onChanged(next)
                        }
                    }
                }
            }
            listener = callback
            try {
                manager.registerNetworkCallback(
                    NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                        .build(),
                    callback,
                )
            } catch (error: RuntimeException) {
                listener = null
                throw error
            }
        }
    }

    override fun close() {
        val retired = synchronized(lock) {
            listener.also {
                listener = null
                observed.clear()
                published = emptyList()
                passwordless = false
            }
        }
        retired?.let { runCatching { manager.unregisterNetworkCallback(it) } }
    }
}
