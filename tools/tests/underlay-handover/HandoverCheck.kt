package io.weave.client.core.vpn

import android.net.*
import android.net.NetworkCapabilities as C
import android.os.Build

private val wifi = Network(10)
private val cell = Network(20)

private fun caps(network: Network, validated: Boolean = true, suspended: Boolean = false,
                 vpn: Boolean = false, captive: Boolean = false): C = C(
    if (network == wifi) C.TRANSPORT_WIFI else C.TRANSPORT_CELLULAR,
    buildSet {
        add(C.NET_CAPABILITY_INTERNET); add(C.NET_CAPABILITY_NOT_RESTRICTED)
        if (!vpn) add(C.NET_CAPABILITY_NOT_VPN)
        if (validated) add(C.NET_CAPABILITY_VALIDATED)
        if (captive) add(C.NET_CAPABILITY_CAPTIVE_PORTAL)
        if (!suspended) add(C.NET_CAPABILITY_NOT_SUSPENDED)
    },
)

private class Scenario(api: Int) {
    val cm = ConnectivityManager()
    val updates = mutableListOf<Network?>()
    val pathChanges = mutableListOf<Network>()
    val monitor = UnderlyingNetworkMonitor(cm, { updates.add(it.first()) },
        { check(it.isEmpty()); updates.add(null) }, { pathChanges.add(it) })
    init { Build.VERSION.SDK_INT = api; monitor.start() }
    fun capabilities(net: Network, value: C = caps(net)) {
        cm.snapshots[net] = value
        cm.callbacks.onCapabilitiesChanged(net, value)
    }
    fun link(net: Network, iface: String) = cm.callbacks.onLinkPropertiesChanged(net, LinkProperties(iface))
    fun lost(net: Network) { cm.snapshots.remove(net); cm.callbacks.onLost(net) }
    fun latest(vararg net: Network) {
        val observed = monitor.currentNetworks()
        check(observed == net.toList()) { "expected ${net.toList()}, found $observed" }
    }
}

fun main() {
    val failures = mutableListOf<String>()
    fun test(name: String, api: Int = 35, block: Scenario.() -> Unit) {
        try { Scenario(api).apply(block); println("PASS $name") }
        catch (e: Exception) { failures += name; println("FAIL $name: ${e.message}") }
    }

    test("cold start announces only the final preferred path for either OS enumeration order") {
        for (discovery in listOf(listOf(cell, wifi), listOf(wifi, cell))) {
            monitor.stop(); cm.snapshots.clear(); updates.clear()
            discovery.forEach { cm.snapshots[it] = caps(it) }
            monitor.start()
            check(updates == listOf(wifi)) { "intermediate paths published: $updates" }
            latest(wifi, cell)
        }
    }
    test("unavailable startup capability snapshot waits for callback; other paths still seed") {
        monitor.stop(); cm.snapshots[cell] = caps(cell); cm.snapshots[wifi] = caps(wifi)
        cm.duringCapabilitiesRead = { throw SecurityException("snapshot unavailable") }
        monitor.start(); latest(wifi)
        capabilities(cell); latest(wifi, cell)
    }
    test("unreadable active fallback never guesses a usable path, then recovers on callback") {
        cm.activeNetwork = wifi; cm.snapshots[wifi] = caps(wifi)
        cm.duringCapabilitiesRead = { throw SecurityException("snapshot unavailable") }
        latest()
        capabilities(wifi); latest(wifi)
    }
    test("new transport outranks a retiring validated transport only during handover") {
        capabilities(wifi); capabilities(cell, caps(cell, validated = false))
        latest(wifi, cell)
        cm.callbacks.onLosing(wifi, 3000)
        latest(cell, wifi)
        lost(cell); latest(wifi) // last resort remains usable
        lost(wifi); latest(); check(updates.last() == null)
    }
    test("confirmed login portal does not steal a usable path or get discarded as last resort") {
        capabilities(wifi, caps(wifi, validated = false, captive = true))
        capabilities(cell, caps(cell, validated = false)); latest(cell, wifi)
        cm.callbacks.onLosing(cell, 3000); latest(cell, wifi)
        lost(cell); latest(wifi)
    }
    test("suspended transport cannot win until resumed, API 28", 28) {
        capabilities(wifi); capabilities(cell, caps(cell, validated = false))
        capabilities(wifi, caps(wifi, suspended = true)); latest(cell)
        capabilities(wifi); latest(wifi, cell)
    }
    test("suspended-only and synchronous active fallback both wait") {
        cm.activeNetwork = wifi
        capabilities(wifi); capabilities(wifi, caps(wifi, suspended = true))
        latest(); check(updates.last() == null)
        capabilities(wifi); latest(wifi)
    }
    test("older Android does not require unavailable suspension capability", 27) {
        capabilities(wifi, caps(wifi, suspended = true)); latest(wifi)
    }
    test("secondary link churn does not notify tunnel owner, API 26", 26) {
        capabilities(wifi); updates.clear()
        capabilities(cell); latest(wifi, cell)
        link(cell, "cell0"); link(cell, "cell1")
        cm.callbacks.onLosing(cell, 2000); lost(cell)
        check(updates.isEmpty() && pathChanges.isEmpty()) { "spurious owner notifications: $updates" }
    }
    test("preferred path update is reported once and identical repeat ignored", 27) {
        capabilities(wifi); updates.clear()
        link(wifi, "w0"); link(wifi, "w1"); link(wifi, "w1")
        check(updates == listOf(wifi)); check(pathChanges == listOf(wifi))
    }
    test("blocked and VPN transports stay excluded; unblocking restores the Wi-Fi") {
        capabilities(wifi); cm.activeNetwork = wifi
        cm.callbacks.onBlockedStatusChanged(wifi, true); latest()
        capabilities(cell, caps(cell, vpn = true)); latest()
        cm.callbacks.onBlockedStatusChanged(wifi, false); latest(wifi)
    }
    test("real primary changes including loss still reach service", 26) {
        capabilities(cell); capabilities(wifi); lost(wifi); lost(cell); lost(cell)
        check(updates == listOf(cell, wifi, cell, null))
    }
    test("initial and unchanged properties do not retrigger after restart") {
        capabilities(wifi); link(wifi, "old"); monitor.stop(); updates.clear()
        monitor.start(); link(wifi, "new")
        check(updates == listOf(wifi) && pathChanges.isEmpty())
    }
    test("VPN-only startup seed does not suppress eligible Wi-Fi arriving before callbacks") {
        monitor.stop(); cm.snapshots[cell] = caps(cell, vpn = true); monitor.start()
        cm.activeNetwork = wifi; cm.snapshots[wifi] = caps(wifi); latest(wifi)
        cm.callbacks.onBlockedStatusChanged(wifi, false); latest(wifi)
        cm.callbacks.onBlockedStatusChanged(wifi, true); latest()
        cm.callbacks.onBlockedStatusChanged(wifi, false); latest(wifi)
    }
    test("early loss excludes only the retired handle until first usable callback") {
        cm.snapshots[cell] = caps(cell); cm.activeNetwork = cell
        cm.callbacks.onLost(cell); latest()
        cm.snapshots[wifi] = caps(wifi); cm.activeNetwork = wifi; latest(wifi)
    }
    test("first usable callback racing synchronous lookup returns the callback's actual upstream") {
        cm.activeNetwork = cell
        cm.snapshots[cell] = caps(cell)
        cm.duringCapabilitiesRead = { capabilities(wifi) }
        latest(wifi)
        check(updates == listOf(wifi)) // a read must not notify the observer
    }
    test("OS activeNetwork lag cannot resurrect an already lost link") {
        cm.activeNetwork = wifi; capabilities(wifi)
        // Android can still return the previous default and its capabilities to synchronous callers.
        cm.callbacks.onLost(wifi); latest()
        capabilities(cell); latest(cell); check(updates == listOf(wifi, null, cell))
    }
    test("a queued callback from a stopped monitor cannot replace its successor") {
        capabilities(wifi)
        val retired = cm.callbacks
        monitor.stop(); monitor.start()
        retired.onLost(wifi); latest(wifi)
        retired.onCapabilitiesChanged(cell, caps(cell)); latest(wifi)
    }
    test("both handover directions, radio gap and bursty callbacks work without a foreground activity") {
        capabilities(wifi)
        repeat(3) { capabilities(cell) }
        lost(wifi)
        capabilities(wifi)
        lost(cell)
        lost(wifi)
        capabilities(cell)
        capabilities(wifi)
        check(updates == listOf(wifi, cell, wifi, null, cell, wifi)) { "missed transition: $updates" }
    }
    test("VPN disappearing behind a stable cellular path signals a single background check") {
        capabilities(wifi); capabilities(cell); lost(wifi)
        val default = checkNotNull(cm.defaultCallback) { "no observer for a lost VPN route" }
        val tunnel = Network(42)
        default.onCapabilitiesChanged(tunnel, C(C.TRANSPORT_VPN, emptySet()))
        default.onLost(tunnel)
        default.onCapabilitiesChanged(cell, caps(cell))
        default.onLost(tunnel)
        check(pathChanges == listOf(cell)) { "recovery hints: $pathChanges" }
        latest(cell)
    }
    test("default switched directly to physical; delayed old VPN loss cannot invalidate its replacement") {
        capabilities(wifi)
        val default = checkNotNull(cm.defaultCallback) { "no default network observer" }
        val tunnel = Network(42); val newer = Network(43)
        default.onCapabilitiesChanged(tunnel, C(C.TRANSPORT_VPN, emptySet()))
        default.onCapabilitiesChanged(newer, C(C.TRANSPORT_VPN, emptySet()))
        default.onLost(tunnel)
        check(pathChanges.isEmpty())
        default.onCapabilitiesChanged(wifi, caps(wifi))
        default.onLost(newer)
        check(pathChanges == listOf(wifi))
    }
    test("stopping unregisters both callbacks and rejects retired VPN events") {
        capabilities(wifi)
        val old = checkNotNull(cm.defaultCallback)
        old.onCapabilitiesChanged(Network(42), C(C.TRANSPORT_VPN, emptySet()))
        monitor.stop()
        check(cm.defaultCallback == null)
        monitor.start()
        old.onLost(Network(42))
        check(pathChanges.isEmpty())
        monitor.stop()
        cm.allowDefaultCallback = false
        monitor.start(); latest(wifi)
        lost(wifi); capabilities(cell); latest(cell)
        monitor.stop()
    }
    check(failures.isEmpty()) { "Failing cases: $failures" }
}
