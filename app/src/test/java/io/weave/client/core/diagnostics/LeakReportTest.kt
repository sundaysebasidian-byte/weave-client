package io.weave.client.core.diagnostics

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LeakReportTest {
    private val exit = "203.0.113.7"
    private val home = "198.51.100.20"
    private val good = LeakEvidence(
        ipv4 = LeakPath.TUNNEL, ipv6 = LeakPath.NONE, exits = setOf(exit), own = setOf(home), plainDnsAnswered = true,
        resolver = listOf("192.0.2.99"), dotOpen = false, stun = null, addedCertificates = emptyList(),
    )

    private fun findings(e: LeakEvidence) = LeakReport.of(e, 1).results.map { it.finding }.toSet()
    private fun evidence(e: LeakEvidence, finding: LeakFinding) = LeakReport.of(e, 1).results.single { it.finding == finding }.evidence

    @Test fun `a sound connection has nothing to report`() {
        val report = LeakReport.of(good, 1)
        assertEquals(0, report.leaks + report.notices)
        assertEquals(7, report.confirmed)
        assertEquals(setOf(LeakFinding.TUNNEL_ONE_FAMILY, LeakFinding.ADDRESS_HIDDEN, LeakFinding.DNS_CAPTURED, LeakFinding.RESOLVER_BLIND,
            LeakFinding.DOT_BLOCKED, LeakFinding.STUN_SILENT, LeakFinding.CERTIFICATES_CLEAN), findings(good))
    }

    @Test fun `every kind of leak is found and comes first`() {
        val bad = good.copy(ipv6 = LeakPath.OUTSIDE, exits = setOf(home), resolver = listOf("192.0.2.99", "edns0-client-subnet 198.51.100.0/24"),
            dotOpen = true, stun = home, addedCertificates = listOf("Office proxy"))
        val report = LeakReport.of(bad, 1)
        assertEquals(4, report.leaks)
        assertEquals(2, report.notices)
        assertTrue(report.results.take(4).all { it.finding.verdict == LeakVerdict.LEAK })
        assertEquals("IPv6", evidence(bad, LeakFinding.TUNNEL_BYPASSED))
        assertEquals("198.51.100.0/24", evidence(bad, LeakFinding.RESOLVER_SEES_ADDRESS))
        assertEquals("Office proxy", evidence(bad, LeakFinding.CERTIFICATES_ADDED))
    }

    @Test fun `silence without a working exit proves nothing`() {
        val offline = good.copy(exits = emptySet(), own = emptySet(), plainDnsAnswered = false, resolver = emptyList(), dotOpen = null)
        assertEquals(setOf(LeakFinding.TUNNEL_ONE_FAMILY, LeakFinding.ADDRESS_UNKNOWN, LeakFinding.DNS_SILENT, LeakFinding.RESOLVER_UNKNOWN,
            LeakFinding.DOT_UNKNOWN, LeakFinding.STUN_UNKNOWN, LeakFinding.CERTIFICATES_CLEAN), findings(offline))
        assertTrue(LeakFinding.DOT_UNKNOWN in findings(offline.copy(dotOpen = false)))
    }

    @Test fun `a passed on subnet that is not ours is fine and an unknown own address is not`() {
        assertTrue(LeakFinding.RESOLVER_BLIND in findings(good.copy(resolver = listOf("192.0.2.99", "edns0-client-subnet 203.0.113.0/24"))))
        assertTrue(LeakFinding.RESOLVER_UNKNOWN in findings(good.copy(own = emptySet())))
    }

    @Test fun `STUN answers are compared with both addresses`() {
        assertTrue(LeakFinding.STUN_EXIT in findings(good.copy(stun = exit)))
        assertTrue(LeakFinding.STUN_OTHER in findings(good.copy(stun = "192.0.2.1")))
    }

    @Test fun `subnets match by bits and never look up names`() {
        assertTrue(LeakReport.inNetwork(home, "198.51.100.0/24"))
        assertTrue(LeakReport.inNetwork("198.51.101.1", "198.51.100.0/23"))
        assertFalse(LeakReport.inNetwork("198.51.102.1", "198.51.100.0/23"))
        assertTrue(LeakReport.inNetwork("2001:db8:1::5", "2001:db8::/32"))
        for (bad in listOf("0.0.0.0/0", "198.51.100.0", "198.51.100.0/99", "2001:db8::/32", "host.example/24", "/24", "abc/8")) {
            assertFalse(bad, LeakReport.inNetwork(home, bad))
        }
    }

    @Test fun `TXT records are read from compressed replies and damaged ones are ignored`() {
        val question = DnsMessage.text(LeakProbe.RESOLVER_NAME)
        fun record(text: String) = byteArrayOf(0xc0.toByte(), 12, 0, 16, 0, 1, 0, 0, 0, 60, 0, (text.length + 1).toByte(), text.length.toByte()) +
            text.toByteArray()
        val reply = ByteArrayOutputStream().apply {
            write(question.copyOf().also { it[2] = 0x81.toByte(); it[7] = 3 })
            write(record("192.0.2.99")); write(record("edns0-client-subnet 198.51.100.0/24")); write(record("<script>"))
        }.toByteArray()
        assertTrue(DnsMessage.answers(question, reply))
        assertFalse("a question is not an answer", DnsMessage.answers(question, question))
        assertEquals(listOf("192.0.2.99", "edns0-client-subnet 198.51.100.0/24"), DnsMessage.texts(reply))
        for (size in 0 until reply.size) DnsMessage.texts(reply.copyOf(size)) // must not throw
    }

    @Test fun `STUN addresses are unmasked and damaged replies are ignored`() {
        val question = StunMessage.question()
        val masked = byteArrayOf(203.toByte(), 0, 113, 7).mapIndexed { i, b -> (b.toInt() xor question[4 + i].toInt()).toByte() }.toByteArray()
        val reply = question.copyOf().also { it[0] = 1; it[3] = 12 } + byteArrayOf(0, 0x20, 0, 8, 0, 1, 0x12, 0x34) + masked
        assertTrue(StunMessage.answers(question, reply))
        assertFalse(StunMessage.answers(StunMessage.question(), reply))
        assertEquals(exit, StunMessage.address(reply))
        assertNull(StunMessage.address(reply.copyOf(reply.size - 1)))
        for (size in 20 until reply.size) StunMessage.address(reply.copyOf(size))
    }
}
