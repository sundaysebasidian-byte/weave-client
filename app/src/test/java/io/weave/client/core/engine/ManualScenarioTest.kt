package io.weave.client.core.engine

import org.junit.Assert.*
import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.bidirectionalUdpOn
import org.junit.Test

class ManualScenarioTest {
    @Test fun gameEvidenceRequiresActualCountersForTheExactTerminal() {
        val row = CoreConnection("id", 10001, "", "udp", "", "", emptyList(), 12, 34, "",
            hasMeasuredCounters = true, observedTerminal = "terminal")
        assertTrue(row.bidirectionalUdpOn("terminal"))
        assertFalse(row.copy(downloadBytes = 0).bidirectionalUdpOn("terminal"))
        assertFalse(row.copy(network = "tcp").bidirectionalUdpOn("terminal"))
        assertFalse(row.copy(hasMeasuredCounters = false).bidirectionalUdpOn("terminal"))
        assertFalse(row.bidirectionalUdpOn("other"))
    }

    @Test fun manualChoiceRanksOnlyKnownObservedCandidates() {
        fun sample(name: String, median: Int, p95: Int, jitter: Int?, ok: Int = 3) =
            NodeHealthSnapshot(name, "fixture", median, 3, ok, jitter, if (ok == 3) 0 else 33, p95)
        val rows = listOf(sample("consistent", 20, 24, 2), sample("low-tail", 16, 21, 5),
            sample("low-median", 10, 39, 8), sample("excluded", 1, 1, 0), sample("lossy", 2, 2, 0, 2))
        val names = rows.map { it.name }.toSet() - "excluded"
        assertEquals("consistent", ManualScenario.GAMING.candidate(rows, names)?.name)
        assertEquals("low-tail", ManualScenario.AI.candidate(rows, names)?.name)
        assertEquals(listOf("low-tail", "consistent", "low-median"), ManualScenario.AI.shortlist(rows, names).map { it.name })
        assertEquals("low-median", ManualScenario.DEVELOPMENT.candidate(rows, names)?.name)
        assertNull(ManualScenario.VIDEO.candidate(rows, names))
        assertNull(ManualScenario.DOWNLOAD.candidate(rows, names))
        assertNull(ManualScenario.GAMING.candidate(listOf(sample("low-tail", 12, 21, null)), names))
        assertNull(ManualScenario.AI.candidate(emptyList(), names))
    }
}
