package io.weave.client.subscription
import org.junit.Test
import org.junit.Assert.*
import java.util.concurrent.TimeUnit
class SourceCadenceEvidenceTest {
    @Test fun reportsExactSchedulerEligibilityAcrossPolicyAndClockBoundaries() {
        val hour = TimeUnit.HOURS.toMillis(1)
        for (cadence in SourceCadence.entries)
            for (global in listOf(0, 6, 24, 168))
                for (suggested in listOf(null, 0, 1, 7, 48, 721))
                    for (now in listOf(0L, 1L, 50 * hour, Long.MAX_VALUE))
                        for (updatedAt in listOf(null, 1L, now, now - 1, now - 6 * hour, Long.MAX_VALUE))
                            for (unmetered in listOf(false,true)) {
                                val evidence = cadence.evidence(now, SourceCadenceMetadata(updatedAt,suggested),global,unmetered)
                                assertEquals(cadence.effective(global,suggested),evidence.effectiveHours)
                                assertEquals(cadence.due(now,updatedAt,global,suggested),evidence.eligibility == SourceCadenceEligibility.DUE)
                                assertEquals(unmetered,evidence.unmeteredOnly)
                                if (global <= 0) assertEquals(SourceCadenceEligibility.GLOBAL_OFF,evidence.eligibility)
                                else if (cadence == SourceCadence.PAUSED) assertEquals(SourceCadenceEligibility.PAUSED,evidence.eligibility)
                                else if (now <= 0) assertEquals(SourceCadenceEligibility.CLOCK_UNKNOWN,evidence.eligibility)
                            }
    }
    @Test fun oneHourProviderBoundaryAndLocalFlexAreDifferent() {
        val hour = TimeUnit.HOURS.toMillis(1); val metadata = SourceCadenceMetadata(hour,1)
        assertEquals(SourceCadenceEligibility.WAITING,SourceCadence.INHERIT.evidence(2*hour-1,metadata,24,true).eligibility)
        assertEquals(SourceCadenceEligibility.DUE,SourceCadence.INHERIT.evidence(2*hour,metadata,24,true).eligibility)
        assertEquals(SourceCadenceEligibility.WAITING,SourceCadence.SIX.evidence(6*hour,metadata,24,false).eligibility)
        assertEquals(SourceCadenceEligibility.DUE,SourceCadence.SIX.evidence(6*hour+hour/2,metadata,24,false).eligibility)
    }
}
