package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiagnosticChartValuesTest {
    @Test fun `latency bars use only valid observations and one common scale`() {
        assertNull(observedLatencyFraction(null, 0, 80))
        assertNull(observedLatencyFraction(50, 0, 80))
        assertNull(observedLatencyFraction(-1, 1, 80))
        assertNull(observedLatencyFraction(50, 1, 40))
        assertNull(observedLatencyFraction(50, 1, null))
        assertEquals(0f, observedLatencyFraction(0, 1, 0))
        assertEquals(0.25f, observedLatencyFraction(20, 1, 80))
        assertEquals(1f, observedLatencyFraction(80, 2, 80))
    }

    @Test fun `phase shares include submillisecond durations without inventing a phase`() {
        assertEquals(0.25f, observedHeadersShare(300_000, 75_000))
        assertEquals(0f, observedHeadersShare(100, 0))
        assertEquals(1f, observedHeadersShare(Long.MAX_VALUE, Long.MAX_VALUE))
        assertNull(observedHeadersShare(0, 0))
        assertNull(observedHeadersShare(100, -1))
        assertNull(observedHeadersShare(100, 101))
    }

    @Test fun `no browser candidates is unknown rather than observed or not tested`() {
        assertEquals(BrowserEvidence.NOT_TESTED, browserEvidence(false, false, null, 0))
        assertEquals(BrowserEvidence.RUNNING, browserEvidence(true, false, true, 0))
        assertEquals(BrowserEvidence.UNKNOWN, browserEvidence(false, false, true, 0))
        assertEquals(BrowserEvidence.UNKNOWN, browserEvidence(false, false, false, 1))
        assertEquals(BrowserEvidence.UNKNOWN, browserEvidence(false, true, true, 2))
        assertEquals(BrowserEvidence.OBSERVED, browserEvidence(false, false, true, 2))
    }
}
