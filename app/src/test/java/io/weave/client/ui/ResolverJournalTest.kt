package io.weave.client.ui

import io.weave.client.core.dns.DnsProbeResult
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsTransport
import org.junit.Assert.*
import org.junit.Test

class ResolverJournalTest {
    private val preset = DnsProfile.entries.first { it != DnsProfile.CUSTOM }
    private val transport = DnsTransport.entries.first()
    private val at = 10_000_000_000L
    private fun result(profile: DnsProfile = preset) =
        DnsProbeResult(profile, transport,"secret.fixture.test",null,false,"private text",measured=true,answered=0,attempts=3)

    @Test fun decodeDropsImpossiblePersistedProbeCounts() {
        val valid = "${Long.MAX_VALUE}|${preset.name}|${transport.name}|1|2"
        val malformed = listOf(
            "0|${preset.name}|${transport.name}|1|2",
            "-1|${preset.name}|${transport.name}|1|2",
            "2|${preset.name}|${transport.name}|-1|2",
            "3|${preset.name}|${transport.name}|4|3",
            "4|${preset.name}|${transport.name}|1|0",
            "5|CUSTOM|${transport.name}|1|2",
        ).joinToString("\n")
        val decoded = ResolverJournal.decode("$valid\n$malformed")
        assertEquals(listOf(ResolverTally(Long.MAX_VALUE, preset, transport, 1, 2)), decoded)
    }

@Test fun recordOnlyCompletedRealPresetComparisons() {
        val state = DnsProbeState(results=mapOf(preset to result(),DnsProfile.CUSTOM to result(DnsProfile.CUSTOM)),completedAtMs=at)
        assertTrue(ResolverJournal.from(state.copy(running=true)).isEmpty())
        assertTrue(ResolverJournal.from(state.copy(completedAtMs=null)).isEmpty())
        assertTrue(ResolverJournal.from(state.copy(results=mapOf(preset to result().copy(measured=false)))).isEmpty())
        assertTrue(ResolverJournal.from(state.copy(results=mapOf(preset to result(DnsProfile.CUSTOM)))).isEmpty())
        val records = ResolverJournal.from(state)
        assertEquals(listOf(ResolverTally(at,preset,transport,0,3)),records)
        val encoded = ResolverJournal.encode(records)
        assertFalse(encoded.contains("private"))
        assertFalse(encoded.contains("fixture"))
        assertEquals(records,ResolverJournal.decode(encoded))
    }

    @Test fun scrubInvalidRowsAndLimitByObservationTime() {
        val row = ResolverTally(at,preset,transport,0,3)
        val others = (1L..20L).map { row.copy(at=at-it) }
        val bad = listOf(row.copy(at=at+1),row.copy(at=at-ResolverJournal.WEEK),row.copy(answers=4),row.copy(preset=DnsProfile.CUSTOM))
        val kept = ResolverJournal.retained(others + row + row + bad,at)
        assertEquals(12,kept.size)
        assertEquals(row,kept.first())
        assertEquals(at-11,kept.last().at)
        assertTrue(ResolverJournal.decode("0|private|custom|8|1").isEmpty())
    }
}
