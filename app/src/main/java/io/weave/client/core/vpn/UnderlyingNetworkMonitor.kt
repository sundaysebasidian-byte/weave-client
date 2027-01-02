package io.weave.client.core.vpn

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * Watches usable, non-VPN networks so the VPN cannot accidentally react to itself.
 *
 * Android does not mark every working Chinese Wi‑Fi/mobile network as VALIDATED immediately
 * (some captive portals and carrier DNS paths intentionally omit that capability). Treating
 * VALIDATED as a hard gate makes the proxy fail closed before its first protected socket is even
 * created. We still prefer validated networks when ordering candidates; an unvalidated physical
 * network is only a transport fallback and never receives app traffic outside the TUN.
 */
internal class UnderlyingNetworkMonitor(
    private val connectivityManager: ConnectivityManager,
    private val onNetworkChanged: (List<Network>) -> Unit,
    private val onUnavailable: (List<Network>) -> Unit,
    private val onPathChanged: (Network) -> Unit = {},
    private val onBackupAvailable: () -> Unit = {},
    private val onProfileChanged: () -> Unit = {},
) {
    private val paths = NetworkPathChanges<Network, List<String>>()
    private val handover = DualStackHandover<Network>()
    private val tracker = NetworkAvailabilityTracker<Network>()
    private val capabilityLock = Any()
    private val capabilities = mutableMapOf<Network, NetworkCapabilities>()
    private val blockedNetworks = mutableSetOf<Network>()
    private val losingUntil = mutableMapOf<Network, Long>()
    @Volatile
    private var registered = false
    @Volatile
    private var lastPublished: List<Network> = emptyList()

    // Synchronous activeNetwork is only a startup fallback until the first usable link has
    // been observed. A VPN, a blocked network or incomplete callbacks cannot close that window.
    @Volatile private var sawUsableLink = false
    private val lostDuringStartup = mutableSetOf<Network>()
    private var listener: ConnectivityManager.NetworkCallback? = null

    private var routeObserver: ConnectivityManager.NetworkCallback? = null

    // The INTERNET + NOT_VPN callback cannot tell us that Android dropped the app's VPN
    // default while its physical uplink stayed usable. Observe that edge independently;
    // never add the VPN to the underlay list or do synchronous OS queries in callbacks.
    private fun observeVpnRoute() = object : ConnectivityManager.NetworkCallback() {
        private var tunnel: Network? = null

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            synchronized(this@UnderlyingNetworkMonitor) {
                if (routeObserver !== this) return@synchronized
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    tunnel = network
                } else {
                    lostTunnel()
                }
            }

        override fun onLost(network: Network) = synchronized(this@UnderlyingNetworkMonitor) {
            if (routeObserver === this && network == tunnel) lostTunnel()
        }

        private fun lostTunnel() {
            if (tunnel == null) return
            tunnel = null
            lastPublished.firstOrNull()?.let(onPathChanged)
        }
    }

    private fun createCallback() = object : ConnectivityManager.NetworkCallback() {
        private inline fun event(action: () -> Unit): Unit = synchronized(this@UnderlyingNetworkMonitor) {
            if (listener === this) action()
        }

        override fun onAvailable(network: Network) = event {
            synchronized(capabilityLock) { losingUntil -= network; lostDuringStartup -= network }
            // API 26+ follows this callback with an ordered capability snapshot.
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities,
        ) = event {
            val previous = rememberCapabilities(network, networkCapabilities)
            val preferredBefore = lastPublished.firstOrNull()
            val preferredNow = update(network, networkCapabilities.isEligible() && !isBlocked(network)).firstOrNull()
            // Android can mark the same Wi-Fi as metered without changing the route or any link
            // property. Refresh the chosen scene only; a physical handover is unnecessary.
            if (network == preferredBefore && network == preferredNow && previous != null &&
                (previous.profileLink() != networkCapabilities.profileLink() ||
                    previous.isMetered() != networkCapabilities.isMetered())
            ) onProfileChanged()
        }

        override fun onLost(network: Network) = event {
            forgetNetwork(network)
            update(network, false)
        }

        override fun onLosing(network: Network, maxMsToLive: Int) = event {
            // A handover can keep the old Network in the callback set until onLost(). Keep it as a
            // last-resort fallback, but prefer a newly available Wi-Fi/cellular network so new
            // protected sockets do not continue opening on a route that is about to disappear.
            synchronized(capabilityLock) {
                losingUntil[network] = android.os.SystemClock.elapsedRealtime() + maxMsToLive
            }
            publishCurrent()
        }

        override fun onLinkPropertiesChanged(
            network: Network,
            linkProperties: android.net.LinkProperties,
        ) = event {
            // DHCP, IPv6 prefix and carrier DNS changes do not necessarily change capabilities.
            // They still invalidate a long-lived protected socket path, so feed the same debounced
            // recovery path used for a Wi-Fi/cellular handover.
            // Keep one route snapshot for the path signature and, only on the
            // preferred link, the default-family check below.
            val routes = linkProperties.routes
            val snapshot = listOf(
                linkProperties.interfaceName.orEmpty(),
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    linkProperties.mtu.toString()
                } else "",
                linkProperties.linkAddresses.map { it.toString() }.sorted().joinToString(),
                routes.map { it.toString() }.sorted().joinToString(),
                linkProperties.dnsServers.joinToString { it.hostAddress.orEmpty() },
            )
            val changed = paths.changed(network, snapshot)
            val networks = publishCurrent(changedPath = network.takeIf { changed })
            if (networks.firstOrNull() != network) return@event
            var defaultV4 = false
            var defaultV6 = false
            for (route in routes) if (route.isDefaultRoute) {
                when (route.destination.address) {
                    is java.net.Inet4Address -> defaultV4 = true
                    is java.net.Inet6Address -> defaultV6 = true
                    else -> Unit
                }
                if (defaultV4 && defaultV6) break
            }
            val merged = handover.observe(
                network, linkProperties.interfaceName, ipv4 = defaultV4, ipv6 = defaultV6,
            )
            if (changed && !merged) onPathChanged(network)
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = event {
            setBlocked(network, blocked)
            update(network, !blocked && capabilitiesFor(network).isEligible())
        }
    }

    suspend fun awaitSecondRoute(network: Network, current: () -> Boolean) =
        handover.awaitSecondRoute(network, current)

    @Synchronized fun start() {
        if (registered) return
        val callback = createCallback()
        listener = callback
        registered = true
        try {
            connectivityManager.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                    .build(),
                callback,
            )
        } catch (error: Throwable) {
            registered = false
            listener = null
            throw error
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val observer = observeVpnRoute()
            routeObserver = observer
            try {
                connectivityManager.registerDefaultNetworkCallback(observer)
            } catch (_: RuntimeException) {
                // An OEM may deny a second callback. Physical handovers still run the same check.
                routeObserver = null
            }
        }
        // Callbacks deliver their initial state asynchronously. Seed it synchronously so the
        // first proxy socket cannot race ahead of validated-network discovery.
        initialNetworks().forEach { network ->
            snapshotIfVisible(network)?.let { snapshot ->
                rememberCapabilities(network, snapshot)
                recordEligibility(network, snapshot.isEligible() && !isBlocked(network))
            }
        }
        // allNetworks has no preference order. Do not announce a temporary mobile path while
        // the same snapshot still contains the preferred Wi-Fi/Ethernet path.
        publishCurrent()
    }

    @Synchronized fun stop() {
        if (!registered) return
        // Flip the guard before unregistering. Android may deliver a callback already queued on
        // another thread after unregisterNetworkCallback() returns.
        registered = false
        val retired = listener
        listener = null
        val retiredObserver = routeObserver
        routeObserver = null
        retiredObserver?.let { runCatching { connectivityManager.unregisterNetworkCallback(it) } }
        retired?.let { runCatching { connectivityManager.unregisterNetworkCallback(it) } }
        tracker.clear()
        paths.clear()
        handover.clear()
        synchronized(capabilityLock) {
            sawUsableLink = false
            lostDuringStartup.clear()
            capabilities.clear()
            blockedNetworks.clear()
            losingUntil.clear()
        }
        lastPublished = emptyList()
    }

    fun currentNetworks(): List<Network> {
        if (!registered) return emptyList()
        // Read the latch before the list: if it was set, the insertion that set it is
        // already visible. If it flips during the OS lookup, use a fresh tracked result.
        val startupWindow = !sawUsableLink
        val tracked = orderedNetworks()
        if (tracked.isNotEmpty() || !startupWindow) return tracked
        // A callback can be registered in the small window between ConnectivityManager
        // publishing activeNetwork and delivering its capability callback. Seed the first TUN
        // synchronously from activeNetwork so the core does not fail just because of that race.
        val active = try { connectivityManager.activeNetwork } catch (_: SecurityException) { null }
        val fromSystem = active?.let(::snapshotIfVisible)
        val fallback = synchronized(capabilityLock) {
            if (registered && active != null && active !in blockedNetworks && active !in lostDuringStartup &&
                (capabilities[active] ?: fromSystem).isEligible()) listOf(active) else emptyList()
        }
        return if (sawUsableLink) orderedNetworks() else fallback
    }

    private fun initialNetworks(): List<Network> {
        // Deprecated in favour of callbacks, which are already the source of truth after startup.
        // A one-time snapshot is still needed here to avoid racing the first protected socket.
        @Suppress("DEPRECATION")
        return try { connectivityManager.allNetworks.toList() } catch (_: SecurityException) { emptyList() }
    }

    // Registration still has to succeed. An unavailable optional startup snapshot is not a
    // failed tunnel: only use actual eligible callbacks until the system exposes a snapshot.
    private fun snapshotIfVisible(network: Network): NetworkCapabilities? =
        try { connectivityManager.getNetworkCapabilities(network) } catch (_: SecurityException) { null }

    private fun update(network: Network, eligible: Boolean): List<Network> {
        recordEligibility(network, eligible)
        return publishCurrent()
    }

    private fun recordEligibility(network: Network, eligible: Boolean) {
        tracker.update(network, eligible)
        if (eligible && !sawUsableLink) synchronized(capabilityLock) {
            sawUsableLink = true
            lostDuringStartup.clear()
        }
    }

    @Synchronized
    private fun publishCurrent(changedPath: Network? = null): List<Network> {
        if (!registered) return emptyList()
        val networks = orderedNetworks()
        val preferred = networks.firstOrNull()
        // The VPN service consumes the first network. A backup joining, changing DHCP or
        // disappearing must not restart a healthy tunnel, particularly on Android 8/9. Keep
        // reporting changes to the preferred link itself so its VPN metadata can be refreshed.
        val previous = lastPublished
        lastPublished = networks
        if (preferred == previous.firstOrNull() && (preferred == null || preferred != changedPath)) {
            if (networks.size > 1 && networks.any { it !in previous }) onBackupAvailable()
            return networks
        }
        if (networks.isEmpty()) {
            onUnavailable(networks)
        } else {
            onNetworkChanged(networks)
        }
        return networks
    }

    private data class RankedNetwork(
        val network: Network,
        val validated: Boolean,
        val captive: Boolean,
        val losing: Boolean,
        val preference: Int,
    )

    private fun orderedNetworks(): List<Network> {
        val available = tracker.snapshot()
        if (available.isEmpty()) return emptyList()
        if (available.size == 1) {
            val network = available[0]
            // Tracker snapshots are immutable and replaced, never mutated, on update.
            // A single eligible path has no ranking decision: keep the same locked
            // eligibility/block check and return the existing stable snapshot.
            return synchronized(capabilityLock) {
                if (capabilities[network].isEligible() && network !in blockedNetworks) {
                    available
                } else emptyList()
            }
        }
        val ranked = ArrayList<RankedNetwork>(available.size)
        synchronized(capabilityLock) {
            val now = android.os.SystemClock.elapsedRealtime()
            for (network in available) {
                val value = capabilities[network] ?: continue
                if (!value.isEligible() || network in blockedNetworks) continue
                ranked.add(RankedNetwork(network, value.isValidated(),
                    value.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                    (losingUntil[network] ?: now) > now, networkPreference(value)))
            }
        }
        // The ranked array belongs only to this invocation. Sorting it in place
        // avoids a second ranked collection, without changing the comparator.
        ranked.sortWith(networkOrder)
        return ranked.map { it.network }
    }

    private companion object {
        // A declared login portal is not a replacement internet path; retain it only when
        // no other path remains. Missing VALIDATED alone does not imply a portal.
        val networkOrder = compareBy<RankedNetwork> { it.captive }.thenBy { it.losing }
            .thenByDescending { it.validated }.thenBy { it.preference }.thenBy { it.network.networkHandle }
    }

    private fun rememberCapabilities(network: Network, value: NetworkCapabilities): NetworkCapabilities? =
        synchronized(capabilityLock) { capabilities.put(network, value) }

    private fun capabilitiesFor(network: Network): NetworkCapabilities? =
        synchronized(capabilityLock) { capabilities[network] }

    private fun setBlocked(network: Network, blocked: Boolean) {
        synchronized(capabilityLock) {
            if (blocked) blockedNetworks += network else blockedNetworks -= network
        }
    }

    private fun isBlocked(network: Network): Boolean =
        synchronized(capabilityLock) { network in blockedNetworks }

    private fun forgetNetwork(network: Network) {
        paths.remove(network)
        synchronized(capabilityLock) {
            if (!sawUsableLink) lostDuringStartup += network
            capabilities -= network
            blockedNetworks -= network
            losingUntil -= network
        }
    }

    private fun networkPreference(capabilities: NetworkCapabilities?): Int = when {
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> 0
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> 1
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> 2
        else -> 3
    }

    private fun NetworkCapabilities?.isEligible(): Boolean =
        this != null &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
            (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P ||
                hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED))

    private fun NetworkCapabilities?.isValidated(): Boolean =
        this != null && hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
