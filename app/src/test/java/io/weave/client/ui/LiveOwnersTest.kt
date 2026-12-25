package io.weave.client.ui

import android.net.wifi.WifiInfo
import io.weave.client.core.control.CoreAppPolicy
import io.weave.client.core.control.withLiveOwners
import io.weave.client.core.diagnostics.*
import io.weave.client.core.vpn.TrustedWifiId
import io.weave.client.domain.ProxyNode
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class LiveOwnersTest {
    private val start = "2026-02-01T00:00:00Z"
    private val row = CoreConnection("a", 0, "", "tcp", "example.com", "Match", emptyList(),
        10, 20, start, true, "weave:1234abcd:Fixture")

    @Test fun liveLookupAddsNoRestrictionsAndPreservesExistingLimits() {
        val empty = emptyList<CoreAppPolicy>()
        assertSame(empty, empty.withLiveOwners(false, 10100))
        assertSame(empty, empty.withLiveOwners(true, -1))
        assertEquals(listOf(CoreAppPolicy(10100, false, false, 0, 0)), empty.withLiveOwners(true, 10100))
        val limits = listOf(CoreAppPolicy(10123, true, true, 42, 5000))
        assertSame(limits, limits.withLiveOwners(true, 10100))
        assertSame(limits, limits.withLiveOwners(false, 10100))
    }

    @Test fun oneLookupPerLifetimeIncludesFailuresAndEndsWithThePage() {
        val cache = ConnectionOwnerCache()
        var calls = 0
        repeat(3) {
            assertEquals(10123, cache.resolve("one", start) { calls++; 10123 })
            assertEquals(0, cache.resolve("two", start) { calls++; -1 })
            assertEquals(0, cache.resolve("bad", "invalid") { error("missing lifetime") })
        }
        assertEquals(2, calls)
        assertEquals(10124, cache.resolve("one", "2026-02-01T00:00:01Z") { 10124 })
        assertEquals(0, cache.resolve("deferred", start) { null })
        assertEquals(10125, cache.resolve("deferred", start) { 10125 })
        cache.stop()
        assertEquals(0, cache.resolve("deferred", start) { error("retired") })
        assertEquals(0, cache.resolve("new", start) { error("retired") })
    }

    @Test fun lateReplyCannotPublishAfterThePageCloses() {
        val cache = ConnectionOwnerCache()
        val uid = cache.resolve("one", start) {
            cache.stop()
            10123
        }
        assertEquals(0, uid)
    }

    @Test fun closeRequiresTheSamePackageAndInstallationEvenWithTheSameLabel() {
        val app = ConnectionLabel("Reader", Instant.ofEpochMilli(1234), "com.example.reader")
        assertTrue(app.sameInstallation("com.example.reader", 1234))
        assertFalse(app.sameInstallation("com.example.other", 1234))
        assertFalse(app.sameInstallation("com.example.reader", 1235))
        assertFalse(app.sameInstallation(null, null))
        assertFalse(app.copy(packageName = null).sameInstallation(null, 1234))
    }

    @Test fun trafficByNodeUsesTheExitEvenIfNoAppRulesReportedAnOwner() {
        val node = ProxyNode("n1", "Fixture", "", "1234abcd-1", "socks5", null)
        val catalog = TrafficNodes(listOf(node))
        val initial = requireNotNull(row.trafficCounter(catalog))
        val next = requireNotNull(row.copy(downloadBytes = 35).trafficCounter(catalog))
        val key = TrafficKey(EvidenceAxis.NODE, requireNotNull(initial.node))
        val counter = TrafficCounter()
        assertTrue(counter.sample(listOf(initial), 1).isEmpty())
        assertEquals(TrafficCount(0, 15), counter.sample(listOf(next), 2001)[key])
        assertNull(row.trafficCounter(null)?.node)
        assertNull(row.copy(observedTerminal = "DIRECT").trafficCounter(catalog)?.node)
    }

    @Test fun barUsesAllMeasuredTrafficIncludingHiddenApps() {
        val other = row.copy(id = "other", uid = 10124, downloadBytes = 80)
        val missing = row.copy(id = "no-data", hasMeasuredCounters = false)
        val all = measuredTraffic(listOf(row, other, missing))
        val visible = groupSockets(listOf(row, missing), emptyMap()) {}.single()
        assertEquals(0.25f, visible.shareOf(all))
        assertNull(visible.shareOf(0.0))
        assertNull(visible.copy(measured = 0).shareOf(all))
        assertTrue(measuredTraffic(listOf(row.copy(uploadBytes = Long.MAX_VALUE))) > 0.0)
    }

    @Test fun openAndEnhancedOpenCannotBeTrustedAndUnknownIsNotReportedAsOpen() {
        for (security in listOf(WifiInfo.SECURITY_TYPE_OPEN, WifiInfo.SECURITY_TYPE_OWE)) {
            assertTrue(TrustedWifiId.passwordless(security))
            assertNull(TrustedWifiId.from("Fixture", "02:00:00:00:00:42", security))
        }
        assertFalse(TrustedWifiId.passwordless(null))
        assertFalse(TrustedWifiId.passwordless(WifiInfo.SECURITY_TYPE_UNKNOWN))
        assertFalse(TrustedWifiId.passwordless(WifiInfo.SECURITY_TYPE_WEP))
        assertFalse(TrustedWifiId.passwordless(WifiInfo.SECURITY_TYPE_PSK))
    }
}
