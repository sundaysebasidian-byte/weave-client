package io.weave.client.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkRecordsTest {
    private fun request(seq: Long, network: String, host: String, outcome: RecordedRequest.Outcome, up: Long, dial: Long = 0,
        uid: Int = 0, reason: FailureReason? = null) = RecordedRequest(seq, 1000, 900, dial, network, host, 443, uid, "com.secret.app",
        "DomainSuffix · secret-rule.example", listOf("secret-node"), up, 0, outcome, reason)

    private val record = NetworkRecord(true, listOf(
        request(3, "tcp", "secret-site.example", RecordedRequest.Outcome.CLOSED, 517, 80, 10123),
        request(2, "tcp", "2001:db8::1", RecordedRequest.Outcome.FAILED, 0, 5000, reason = FailureReason.TIMEOUT),
        request(1, "udp", "a.example", RecordedRequest.Outcome.CLOSED, 9),
    ), listOf(
        RecordedQuery(5, 1, 30, "Secret-Site.example", "A", RecordedQuery.Source.UPSTREAM, "https://secret-dns.example/dns-query", "DoH",
            listOf("192.0.2.7"), RecordedQuery.Outcome.ANSWERED, null),
        RecordedQuery(4, 1, 8, "gone.example", "A", RecordedQuery.Source.UPSTREAM, "", "secret-transport", emptyList(),
            RecordedQuery.Outcome.EMPTY, FailureReason.NXDOMAIN),
    ))

    @Test fun onlyTcpThatSentDataAndGotNothingBackIsUnanswered() {
        assertEquals(listOf(true, false, false), record.requests.map { it.unanswered })
    }

    @Test fun queriesAreLinkedToAppsThatConnectedToTheSameName() {
        assertEquals(listOf(10123), record.uidsByHost["secret-site.example"])
    }

    private fun diagnosis(
        exit: String, dns: String = "ok", node: String = "ok", target: String = "ok", verified: Boolean = true, local: Boolean = true,
    ): ConnectionDiagnosis {
        fun step(state: String) = when (state) {
            "ok" -> DiagnosisStep(DiagnosisStep.State.OK, 5)
            "failed" -> DiagnosisStep(DiagnosisStep.State.FAILED, 5, FailureReason.TIMEOUT)
            else -> DiagnosisStep.SKIPPED
        }
        return ConnectionDiagnosis(local, step(dns), "Match · secret-rule.example", listOf("secret-node"),
            ConnectionDiagnosis.Exit.valueOf(exit.uppercase()), step(node), step(target), verified)
    }

    @Test fun verdictBlamesTheFirstSegmentThatExplainsTheFailure() {
        val v = ConnectionDiagnosis.Verdict.entries.associateBy { it.name }
        assertEquals(v["OK"], diagnosis("proxy").verdict)
        assertEquals(v["UNVERIFIED"], diagnosis("proxy", verified = false).verdict)
        assertEquals(v["RULE"], diagnosis("reject", target = "skipped").verdict)
        assertEquals(v["NODE"], diagnosis("proxy", node = "failed", target = "failed").verdict)
        assertEquals(v["TARGET"], diagnosis("proxy", target = "failed").verdict)
        // The far end resolves a proxied name, so a local DNS failure is not the cause.
        assertEquals(v["TARGET"], diagnosis("proxy", dns = "failed", target = "failed").verdict)
        assertEquals(v["DNS"], diagnosis("direct", dns = "failed", node = "skipped", target = "failed").verdict)
        assertEquals(v["LOCAL"], diagnosis("direct", node = "skipped", target = "failed", local = false).verdict)
        // Android's probe is blocked on some networks that work, and a working node proves the network.
        assertEquals(v["OK"], diagnosis("proxy", local = false).verdict)
        assertEquals(v["TARGET"], diagnosis("proxy", target = "failed", local = false).verdict)
    }

    @Test fun targetInputAcceptsNamesAddressesAndLinks() {
        fun parse(text: String) = DiagnosisTarget.parse(text)
        assertEquals(DiagnosisTarget("example.com", 443), parse(" Example.com "))
        assertEquals(DiagnosisTarget("example.com", 8443), parse("https://user@example.com:8443/path?token=1#x"))
        assertEquals(DiagnosisTarget("example.com", 80), parse("http://example.com"))
        assertEquals(DiagnosisTarget("2001:db8::1", 443), parse("2001:db8::1"))
        assertEquals(DiagnosisTarget("2001:db8::1", 853), parse("[2001:db8::1]:853"))
        assertEquals(DiagnosisTarget("xn--fsqu00a.xn--0zwm56d", 443), parse("例子.测试"))
        listOf("", " ", "a b", "ftp://a.example", "a.example:0", "a.example:70000", "a.example:x", "[::1", "a..b", "a&uid=1").forEach {
            assertNull(it, parse(it))
        }
    }

    @Test fun reportCarriesNoNamesAddressesOrRules() {
        val usage = RuleUsage(9, 2, listOf(RuleUse(0, "secret-rule.example", "secret-node", 1, 1, true)), emptyList())
        val text = NetworkReport.build("0.8.1", "af0c8cd6aaaaaaaa", 36, true, record, usage, diagnosis("proxy", target = "failed"))
        listOf("secret", "192.0.2", "2001:db8", "10123", "example").forEach { assertFalse(it, text.contains(it, ignoreCase = true)) }
        assertTrue(text, "app=0.8.1; core=af0c8cd6aaaa; api=36; connected=true" in text)
        assertTrue(text, "requests=3; closed=2; failed=1; unanswered=1" in text)
        assertTrue(text, "request_failures timeout=1" in text)
        assertTrue(text, "dns_doh count=1 p50=30 p95=30" in text)
        assertTrue(text, "rules=9; used=2; never_used=7" in text)
        assertTrue(text, "diagnosis=target; exit=proxy" in text)
        assertTrue("app=unknown" in NetworkReport.build("https://secret", "x y", 36, false, NetworkRecord(), null, null))
    }
    @Test fun attributionRequiresAnObservedNameAndDeduplicatesInFirstSeenOrder() {
        val rows = listOf(
            request(1, "tcp", "", RecordedRequest.Outcome.CLOSED, 1, uid = 1),
            request(2, "tcp", " ", RecordedRequest.Outcome.CLOSED, 1, uid = 2),
            request(3, "tcp", "EXAMPLE.COM", RecordedRequest.Outcome.CLOSED, 1, uid = 31),
            request(4, "tcp", "example.com", RecordedRequest.Outcome.CLOSED, 1, uid = 32),
            request(5, "tcp", "example.com", RecordedRequest.Outcome.CLOSED, 1, uid = 31),
            request(6, "tcp", "example.com", RecordedRequest.Outcome.CLOSED, 1, uid = 0),
        )
        assertEquals(mapOf("example.com" to listOf(31, 32)), NetworkRecord(requests = rows).uidsByHost)
    }
    @Test fun untestedTargetCannotClaimSuccessfulDiagnosis() {
        assertEquals(ConnectionDiagnosis.Verdict.UNVERIFIED, diagnosis("proxy", target = "skipped", verified = true).verdict)
    }

    @Test fun malformedIpv6OrBracketedDomainNeverStartsDiagnosis() {
        listOf("2001:::1", "2001::1::", "[example.com]", "[127.0.0.1]:443", "[::ffff:999.2.3.4]").forEach {
            assertNull(it, DiagnosisTarget.parse(it))
        }
        assertEquals(DiagnosisTarget("2001:db8::1", 443), DiagnosisTarget.parse("[2001:db8::1]"))
    }

}
