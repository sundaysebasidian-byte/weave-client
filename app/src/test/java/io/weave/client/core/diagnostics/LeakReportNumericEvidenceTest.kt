package io.weave.client.core.diagnostics

import org.junit.Assert.*
import org.junit.Test

class LeakReportNumericEvidenceTest {
    private fun result(own: Set<String>, resolver: List<String>) =
        LeakReport.of(LeakEvidence(LeakPath.TUNNEL, LeakPath.NONE, setOf("203.0.113.1"),
            own, false, resolver, null, null, null), 1).results.single { it.finding.name.startsWith("RESOLVER_") }

    @Test fun equivalentIpv6SpellingsProveTheSameExposedAddress() {
        val actual = result(setOf("2001:db8:0:0:0:0:0:5"), listOf("2001:db8::5"))
        assertEquals(LeakFinding.RESOLVER_SEES_ADDRESS, actual.finding)
        assertEquals("2001:db8::5", actual.evidence)
        assertEquals(LeakFinding.RESOLVER_BLIND,
            result(setOf("2001:db8::6"), listOf("2001:db8::5")).finding)
    }

    @Test fun malformedEvidenceCannotSupportASafeVerdict() {
        val own = setOf("198.51.100.20")
        assertEquals(LeakFinding.RESOLVER_UNKNOWN, result(own, listOf("not-an-address")).finding)
        assertEquals(LeakFinding.RESOLVER_UNKNOWN,
            result(own, listOf("192.0.2.99", "edns0-client-subnet broken/24")).finding)
        assertEquals(LeakFinding.RESOLVER_UNKNOWN,
            result(own, listOf("192.0.2.99", "edns0-client-subnet 198.51.100.0/99")).finding)
        // Positive numeric disclosure is still real even if another record is malformed.
        assertEquals(LeakFinding.RESOLVER_SEES_ADDRESS,
            result(own, listOf("not-an-address", "edns0-client-subnet 198.51.100.0/24")).finding)
    }

    @Test fun validZeroPrefixAndMappedIpv4KeepTheirExistingMeaning() {
        val own = setOf("198.51.100.20")
        assertEquals(LeakFinding.RESOLVER_BLIND,
            result(own, listOf("192.0.2.99", "edns0-client-subnet 0.0.0.0/0")).finding)
        assertFalse(LeakReport.inNetwork("198.51.100.20", "0.0.0.0/0"))
        assertTrue(LeakReport.inNetwork("::ffff:198.51.100.20", "198.51.100.0/24"))
        assertFalse(LeakReport.inNetwork("2001:db8::1", "198.51.100.0/24"))
        assertTrue(LeakReport.inNetwork("2001:db8:1::2", "2001:db8::/32"))
    }
}
