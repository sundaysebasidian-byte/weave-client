package io.weave.client.core.diagnostics

import org.junit.Assert.*
import org.junit.Test

class NetworkReportCountRegressionTest {
    @Test fun allOutcomeAndReasonCodesRetainSortedExactCountsWithoutLeakingDetails() {
        assertEquals(FailureReason.entries.size, FailureReason.entries.map { it.code }.distinct().size)
        val requests = List(500) { i ->
            RecordedRequest(i.toLong(), 0, 0, 30, "tcp", "secret-host.invalid", 443, 123,
                "secret-app", "secret-rule", listOf("secret-chain"), 10, if (i % 3 == 0) 0 else 10,
                RecordedRequest.Outcome.entries[i % RecordedRequest.Outcome.entries.size],
                if (i % 4 == 0) null else FailureReason.entries[i % FailureReason.entries.size])
        }
        val queries = List(500) { i ->
            RecordedQuery(i.toLong(), 0, 40, "secret-domain.invalid", "A",
                RecordedQuery.Source.entries[i % RecordedQuery.Source.entries.size],
                "secret-dns", if (i % 2 == 0) "DoH" else "secret-transport", listOf("192.0.2.10"),
                RecordedQuery.Outcome.entries[i % RecordedQuery.Outcome.entries.size],
                if (i % 5 == 0) null else FailureReason.entries[i % FailureReason.entries.size])
        }
        fun counts(keys: List<String>) = keys.groupingBy { it }.eachCount().toSortedMap().entries
            .joinToString("; ") { (key, count) -> "$key=$count" }
        val text = NetworkReport.build("0.8.30", "abcdef123456789", 36, true,
            NetworkRecord(true, requests, queries), null, null)
        assertTrue(text.contains("requests=500; " + counts(requests.map { it.outcome.name.lowercase() }) +
            "; unanswered=${requests.count { it.unanswered }}"))
        assertTrue(text.contains("request_failures " + counts(requests.mapNotNull { it.reason?.code })))
        assertTrue(text.contains("dns=500; " + counts(queries.map { it.source.name.lowercase() }) +
            "; " + counts(queries.map { it.outcome.name.lowercase() })))
        assertTrue(text.contains("dns_failures " + counts(queries.mapNotNull { it.reason?.code })))
        assertFalse(text.contains("secret-"))
        assertFalse(text.contains("192.0.2.10"))
    }

    @Test fun emptyReportAndNullReasonsStillHaveOriginalLabelsAndNoFakeCounts() {
        val text = NetworkReport.build("0.8.30", "abcdef123456", 36, false, NetworkRecord(), null, null)
        assertTrue(text.contains("requests=0; none; unanswered=0"))
        assertTrue(text.contains("dns=0; none; none"))
        assertFalse(text.contains("request_failures"))
        assertFalse(text.contains("dns_failures"))
    }
}
