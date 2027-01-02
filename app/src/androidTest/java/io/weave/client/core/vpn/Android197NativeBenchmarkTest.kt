package io.weave.client.core.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.RouteInfo
import android.os.Parcel
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.control.withResolvedControlSnapshot
import java.io.File
import java.net.InetAddress
import kotlin.random.Random
import org.junit.Test

/** Uses actual framework value objects and actual package lookups, not VPN, network or user data. */
class Android197NativeBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val records = ArrayList<String>()
    @Volatile private var sink: Any? = null

    private fun paired(label: String, old: () -> Any?, current: () -> Any?) {
        repeat(24) { if (it % 2 == 0) { sink = old(); sink = current() } else { sink = current(); sink = old() } }
        val prior = ArrayList<Long>()
        val next = ArrayList<Long>()
        val order = List(60) { it % 2 == 0 }.shuffled(Random(197))
        fun one(action: () -> Any?): Long {
            val start = System.nanoTime()
            sink = action()
            return (System.nanoTime() - start).also { check(it > 0) }
        }
        for (first in order) if (first) {
            prior += one(old); next += one(current)
        } else {
            next += one(current); prior += one(old)
        }
        records += "BUILD197-NATIVE $label old=${prior.joinToString(",")} new=${next.joinToString(",")}"
    }

    @Test fun frameworkSnapshotsAndActualPackageResolution() {
        // Package IDs are fixture APKs/system android only; no user app lookup or provider mutation.
        val packages = setOf(context.packageName, "android").sorted()
        check(packages.size == 2)
        var priorLookups = 0
        var currentLookups = 0
        fun resolve(prior: Boolean): Map<String, Int> = packages.associateWith { name ->
            if (prior) priorLookups++ else currentLookups++
            @Suppress("DEPRECATION")
            context.packageManager.getPackageUid(name, 0)
        }
        fun apply(apps: Map<String, Int>) = apps.values.toSet()
        fun old(): Pair<Map<String, Int>, Set<Int>> {
            val status = apply(resolve(true))
            return resolve(true) to status
        }
        fun current() = withResolvedControlSnapshot({ resolve(false) }, ::apply) { apps, status -> apps to status }
        check(old() == current())
        check(priorLookups == 2 * packages.size && currentLookups == packages.size)
        records += "BUILD197-NATIVE-CALLS resolve-C old=$priorLookups new=$currentLookups"
        paired("resolve-C", { repeat(8) { sink = old() }; sink }, { repeat(8) { sink = current() }; sink })
        check(priorLookups == 2 * currentLookups)

        val cm = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
        // The parcel is only a framework immutable identity. Never passed to a socket or service.
        val networks = (0..3).map { token(70_000 + it) }
        for (size in listOf(1, 4)) {
            val pair = monitors(cm)
            for (index in 0 until size) {
                val cap = capabilities(index)
                pair.oldCallback.onCapabilitiesChanged(networks[index], cap)
                pair.currentCallback.onCapabilitiesChanged(networks[index], cap)
            }
            pair.requireSeeded()
            check(pair.oldOrder() == pair.currentOrder() && pair.currentOrder().size == size)
            paired("rank-H-$size", {
                repeat(256) { sink = pair.oldOrder() }; sink
            }, {
                repeat(256) { sink = pair.currentOrder() }; sink
            })
            pair.oldCallback.onBlockedStatusChanged(networks[0], true)
            pair.currentCallback.onBlockedStatusChanged(networks[0], true)
            check(pair.oldOrder() == pair.currentOrder() && networks[0] !in pair.currentOrder())
            pair.oldCallback.onLost(networks[0])
            pair.currentCallback.onLost(networks[0])
            check(pair.oldOrder() == pair.currentOrder())
            check(pair.oldEvents == pair.currentEvents)
        }

        for (preferred in listOf(true, false)) {
            val pair = monitors(cm)
            pair.oldCallback.onCapabilitiesChanged(networks[0], capabilities(0))
            pair.currentCallback.onCapabilitiesChanged(networks[0], capabilities(0))
            pair.oldCallback.onCapabilitiesChanged(networks[1], capabilities(1))
            pair.currentCallback.onCapabilitiesChanged(networks[1], capabilities(1))
            pair.requireSeeded()
            val network = if (preferred) pair.currentOrder().first() else pair.currentOrder().last()
            check(pair.oldOrder() == pair.currentOrder() && pair.currentOrder().size == 2)
            val link = routeFixture()
            pair.oldCallback.onLinkPropertiesChanged(network, link)
            pair.currentCallback.onLinkPropertiesChanged(network, link)
            check(pair.oldEvents == pair.currentEvents)
            paired("route-I-$preferred", {
                repeat(64) { pair.oldCallback.onLinkPropertiesChanged(network, link) }; pair.oldOrder()
            }, {
                repeat(64) { pair.currentCallback.onLinkPropertiesChanged(network, link) }; pair.currentOrder()
            })
            check(pair.oldEvents == pair.currentEvents && pair.oldOrder() == pair.currentOrder())
            val changed = routeFixture().apply { mtu = 1460 }
            pair.oldCallback.onLinkPropertiesChanged(network, changed)
            pair.currentCallback.onLinkPropertiesChanged(network, changed)
            check(pair.oldEvents == pair.currentEvents)
        }

        // Test-owned artifact only, fresh host run removes old path before invoking named roster.
        File(context.cacheDir, "weave-b197-native-performance.txt").writeText(records.joinToString("\n", postfix = "\n"))
    }

    // Explicit diagnostics, not replacements for the unchanged full native benchmark.
    // Run each method in a fresh instrumentation process; warm only its own cardinality.
    @Test fun isolatedRankingOneFreshProcess() = isolatedRanking(1)
    @Test fun isolatedRankingFourFreshProcess() = isolatedRanking(4)

    private fun isolatedRanking(size: Int) {
        val cm = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
        val pair = monitors(cm)
        val networks = (0 until size).map { token(70_000 + it) }
        for (index in 0 until size) {
            val cap = capabilities(index)
            pair.oldCallback.onCapabilitiesChanged(networks[index], cap)
            pair.currentCallback.onCapabilitiesChanged(networks[index], cap)
        }
        pair.requireSeeded()
        check(pair.oldOrder() == pair.currentOrder() && pair.currentOrder().size == size)
        val prior: () -> Any? = { repeat(256) { sink = pair.oldOrder() }; sink }
        val current: () -> Any? = { repeat(256) { sink = pair.currentOrder() }; sink }
        // Fixed, symmetric 32,768 ranking entries per implementation, plus the
        // original paired() 24 warm rounds; no warm-until-passing or discarded timing blocks.
        repeat(128) { if (it % 2 == 0) { sink = prior(); sink = current() } else {
            sink = current(); sink = prior()
        } }
        paired("isolated-rank-H-$size", prior, current)
        // Outside the unchanged timed workload: the singleton fast path reuses
        // only a stable, immutable tracker snapshot, not a mutable cached list.
        val held = pair.currentOrder()
        val heldOrder = held.toList()
        if (size == 1) {
            check(held === pair.currentOrder())
            check(runCatching { (held as MutableList<Network>).clear() }.isFailure)
        }
        pair.oldCallback.onBlockedStatusChanged(networks[0], true)
        pair.currentCallback.onBlockedStatusChanged(networks[0], true)
        check(pair.oldOrder() == pair.currentOrder() && networks[0] !in pair.currentOrder())
        pair.oldCallback.onLost(networks[0])
        pair.currentCallback.onLost(networks[0])
        check(pair.oldOrder() == pair.currentOrder() && pair.oldEvents == pair.currentEvents)
        check(held == heldOrder)
        val receipt = "BUILD197-ISOLATED-RANK size=$size pid=${android.os.Process.myPid()} warmup=152 pairs=60\n"
        File(context.cacheDir, "weave-b197-native-rank-isolated-$size.txt").writeText(
            receipt + records.joinToString("\n", postfix = "\n")
        )
    }

    private fun token(id: Int): Network {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeInt(id)
            parcel.setDataPosition(0)
            Network.CREATOR.createFromParcel(parcel).also { check(it.networkHandle != 0L) }
        } finally { parcel.recycle() }
    }

    private fun capabilities(index: Int): NetworkCapabilities {
        // Public builder is NetworkRequest.Builder, not hidden NetworkCapabilities.Builder.
        // AOSP NetworkRequest parcel's first value is the complete NetworkCapabilities parcel.
        // Never submit the request to ConnectivityManager. Verify capabilities exactly.
        val transport = if (index % 2 == 0) NetworkCapabilities.TRANSPORT_WIFI else NetworkCapabilities.TRANSPORT_CELLULAR
        val required = intArrayOf(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_NOT_VPN,
            NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED, NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED,
            NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val builder = NetworkRequest.Builder().addTransportType(transport)
        required.forEach { builder.addCapability(it) }
        val request = builder.build()
        val parcel = Parcel.obtain()
        return try {
            request.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            NetworkCapabilities.CREATOR.createFromParcel(parcel).also { cap ->
                check(required.all(cap::hasCapability) && cap.hasTransport(transport))
                check(cap.capabilities.toSet() == request.capabilities.toSet())
                check(request.transportTypes.all(cap::hasTransport))
            }
        } finally { parcel.recycle() }
    }

    private fun routeFixture(): LinkProperties = LinkProperties().apply {
        interfaceName = "weaveFixture0"
        mtu = 1500
        val v4 = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1))
        setDnsServers(listOf(v4))
        for (i in 0 until 32) {
            val dest = InetAddress.getByAddress(byteArrayOf(198.toByte(), 51, i.toByte(), 0))
            addRoute(route(IpPrefix(dest, 24), requireNotNull(interfaceName)))
        }
        addRoute(route(IpPrefix(InetAddress.getByAddress(ByteArray(4)), 0), requireNotNull(interfaceName)))
        addRoute(route(IpPrefix(InetAddress.getByAddress(ByteArray(16)), 0), requireNotNull(interfaceName)))
        check(routes.size == 34)
    }

    private fun route(prefix: IpPrefix, iface: String): RouteInfo {
        // RouteInfo's constructor is hidden; AOSP public CREATOR reads its documented value
        // fields. Construct only synthetic, unrouted framework values and verify every field.
        val parcel = Parcel.obtain()
        return try {
            parcel.writeParcelable(prefix, 0)
            parcel.writeByteArray(null)
            parcel.writeString(iface)
            parcel.writeInt(RouteInfo.RTN_UNICAST)
            parcel.writeInt(0)
            parcel.setDataPosition(0)
            RouteInfo.CREATOR.createFromParcel(parcel).also {
                check(it.destination == prefix && it.getInterface() == iface && it.type == RouteInfo.RTN_UNICAST)
                check((it.gateway == null || it.gateway?.isAnyLocalAddress == true) && it.isDefaultRoute == (prefix.prefixLength == 0))
            }
        } finally { parcel.recycle() }
    }

    private class PairMonitor(
        val old: PriorB197UnderlyingNetworkMonitor,
        val current: UnderlyingNetworkMonitor,
        val oldEvents: MutableList<String>,
        val currentEvents: MutableList<String>,
    ) {
        private fun inject(target: Any): ConnectivityManager.NetworkCallback {
            val type = target.javaClass
            val cb = type.getDeclaredMethod("createCallback").apply { isAccessible = true }
                .invoke(target) as ConnectivityManager.NetworkCallback
            type.getDeclaredField("listener").apply { isAccessible = true }.set(target, cb)
            type.getDeclaredField("registered").apply { isAccessible = true }.setBoolean(target, true)
            return cb
        }
        val oldCallback = inject(old)
        val currentCallback = inject(current)
        private fun seeded(target: Any) = target.javaClass.getDeclaredField("sawUsableLink")
            .apply { isAccessible = true }.getBoolean(target)
        fun requireSeeded() { check(seeded(old) && seeded(current)) }
        fun oldOrder() = old.currentNetworks()
        fun currentOrder() = current.currentNetworks()

    }
    private fun monitors(cm: ConnectivityManager): PairMonitor {
        val a = ArrayList<String>()
        val b = ArrayList<String>()
        fun report(prefix: String, networks: List<Network>) = prefix + networks.map { it.networkHandle }.joinToString(",")
        return PairMonitor(
            PriorB197UnderlyingNetworkMonitor(cm, { a += report("changed", it) }, { a += report("unavailable", it) },
                { a += "path" + it.networkHandle }, { a += "backup" }, { a += "profile" }),
            UnderlyingNetworkMonitor(cm, { b += report("changed", it) }, { b += report("unavailable", it) },
                { b += "path" + it.networkHandle }, { b += "backup" }, { b += "profile" }),
            a, b,
        )
    }
}
