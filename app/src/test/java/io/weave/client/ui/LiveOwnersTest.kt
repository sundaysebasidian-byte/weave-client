package io.weave.client.ui

import android.net.wifi.WifiInfo
import io.weave.client.core.control.CoreAppPolicy
import io.weave.client.core.control.withLiveOwners
import io.weave.client.core.diagnostics.*
import io.weave.client.core.vpn.TrustedWifiId
import io.weave.client.domain.ProxyNode
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LiveOwnersTest {
    private val start = "2026-02-01T00:00:00Z"
    private val row = CoreConnection("a", 0, "", "tcp", "example.com", "Match", emptyList(),
        10, 20, start, true, "weave:1234abcd:Fixture")

    private val whenConnected = Instant.parse(start)
    private fun answer(
        ip: String = "198.18.0.10", host: String = "example.com",
        source: RecordedQuery.Source = RecordedQuery.Source.FAKE_IP,
    ) = RecordedQuery(1, whenConnected.toEpochMilli() - 1, 0, host, "A", source, "", "",
        listOf(ip), RecordedQuery.Outcome.ANSWERED, null)

    private fun mapping(vararg rows: RecordedQuery) = RecordedFakeIps(NetworkRecord(true, queries = rows.toList()))
        .destination("example.com", "192.0.2.1", whenConnected)

    @Test fun onlyOriginalFakeAnswersCanSupplyAnEndpoint() {
        assertEquals("198.18.0.10", mapping(answer(host = "EXAMPLE.COM")))
        assertEquals("198.18.255.254", mapping(answer("198.18.255.254")))
        for (ip in listOf("192.0.2.2", "198.19.0.1", "198.18.256.3", "198.18.00.1", "198.18.1.1:53", "2001:db8::1")) {
            assertNull(ip, mapping(answer(ip)))
        }
        assertNull(mapping(answer().copy(at = whenConnected.toEpochMilli() + 1)))
        assertNull(mapping(answer().copy(type = "AAAA")))
        assertNull(mapping(answer().copy(answers = listOf("198.18.0.10", "198.18.0.11"))))
        assertNull(mapping(answer().copy(outcome = RecordedQuery.Outcome.FAILED)))
        val ipv4 = RecordedFakeIps(NetworkRecord(true, queries = listOf(answer())))
        assertNull(ipv4.destination("example.com", "2001:db8::1", whenConnected))
        assertNull(ipv4.destination("example.com", "::ffff:192.0.2.1", whenConnected))
        assertNull(ipv4.destination("other.example.com", "192.0.2.1", whenConnected))
    }

    @Test fun realAddressExceptionsAndReassignedMappingsAreNeverUsed() {
        for (source in listOf(RecordedQuery.Source.UPSTREAM, RecordedQuery.Source.HOSTS, RecordedQuery.Source.CACHE)) {
            assertNull(mapping(answer(source = source)))
            assertNull(mapping(answer(), answer("192.0.2.2", source = source)))
        }
        assertNull(mapping(answer(), answer("198.18.0.11")))
        assertNull(mapping(answer(), answer(host = "other.example.com")))
        val off = RecordedFakeIps(NetworkRecord(false, queries = listOf(answer())))
        assertNull(off.destination("example.com", "192.0.2.1", whenConnected))
    }

    @Test fun existingAnswersLoadOnceAfterDemandAndCannotSurviveThePage() = runBlocking {
        val cache = ConnectionOwnerCache()
        cache.loadAnswers { error("no fake sockets") }
        cache.requestAnswers()
        assertTrue(cache.needsAnswers)
        cache.loadAnswers { NetworkRecord(true, queries = listOf(answer())) }
        assertEquals("198.18.0.10", cache.answers?.destination("example.com", "192.0.2.1", whenConnected))
        cache.loadAnswers { error("already indexed") }
        cache.stop()
        assertNull(cache.answers)
        cache.requestAnswers()
        cache.loadAnswers { error("retired session") }
        val late = ConnectionOwnerCache()
        late.requestAnswers()
        late.loadAnswers {
            late.stop()
            NetworkRecord(true, queries = listOf(answer()))
        }
        assertNull(late.answers)
    }

    @Test fun portReuseCannotTransferOwnershipAndBothRoundLimitsDeferWork() {
        val cache = ConnectionOwnerCache()
        val sameLocalPort = 4444
        fun owner(id: String, ip: String) = cache.resolve(id, start) {
            when (sameLocalPort to ip) {
                4444 to "198.18.0.10" -> 10123
                4444 to "198.18.0.11" -> 10124
                else -> -1
            }
        }
        assertEquals(10123, owner("old", "198.18.0.10"))
        assertEquals(10124, owner("new", "198.18.0.11"))
        assertEquals(0, owner("gone", "198.18.0.12"))
        var now = 0L
        val count = FakeOwnerBudget { now }
        repeat(32) { assertTrue(count.acquire()) }
        assertFalse(count.acquire())
        val time = FakeOwnerBudget { now }
        now = 60_000_000L
        assertFalse(time.acquire())
    }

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


    @Test fun replacingKnownIdAtCapacityDoesNotEvictAnUnrelatedOwner() {
        val cache = ConnectionOwnerCache()
        repeat(8192) { cache.resolve("id$it", start) { 10123 } }
        assertEquals(10124, cache.resolve("id8191", "2026-02-01T00:00:01Z") { 10124 })
        assertEquals(10123, cache.resolve("id0", start) { error("unrelated owner was evicted") })
    }

    @Test fun speedCopyReusesParsedLifetimeButOrdinaryLifetimeChangesRemainFresh() {
        val initial = requireNotNull(row.startedAtInstant)
        val speed = row.withBytesPerSecond(123)
        assertSame(initial, speed.startedAtInstant)
        assertEquals(123L, speed.bytesPerSecond)
        assertNull(speed.copy(startedAt = "invalid").startedAtInstant)
        assertEquals(Instant.parse("2026-02-01T00:00:01Z"),
            speed.copy(startedAt = "2026-02-01T00:00:01Z").startedAtInstant)
    }

}
