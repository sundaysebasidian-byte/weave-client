package io.weave.client.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LineMeasurementTest {
    private fun report(vararg times: Long?) = LatencyReport(emptyList(),
        times.map { LatencySample(1, it ?: 0, if (it == null) FailureReason.TIMEOUT else null) })

    @Test fun latencySummaryCountsOnlyAnswers() {
        val report = report(100, null, 140, 110)
        assertEquals(3, report.succeeded)
        assertEquals(25, report.failurePercent)
        assertEquals(110L, report.medianMs)
        assertEquals(35L, report.jitterMs)
        assertEquals(FailureReason.TIMEOUT, report.reason)
    }

    @Test fun oneAnswerHasNoJitterAndNoneHasNoMedian() {
        assertNull(report(80).jitterMs)
        assertNull(report(80).reason)
        val dead = report(null, null)
        assertNull(dead.medianMs)
        assertEquals(100, dead.failurePercent)
        assertEquals(100, report().failurePercent)
    }

    @Test fun reliableLinesRankAheadOfFasterFailingOnes() {
        val steady = report(120, 120)
        val quick = report(90, 90)
        val lossy = report(10, null)
        val dead = report(null, null)
        assertEquals(listOf(quick, steady, lossy, dead), listOf(dead, lossy, steady, quick).sortedWith(LatencyReport.BEST_FIRST))
    }

    @Test fun natTypeNeedsBothAnswers() {
        fun nat(mapping: String, filtering: String = "", none: Boolean = false) = UdpReport.nat(none, mapping, filtering)
        assertEquals(UdpReport.Nat.NONE, nat("same", "port", none = true))
        assertEquals(UdpReport.Nat.SYMMETRIC, nat("changed", "open"))
        assertEquals(UdpReport.Nat.CONE, nat("same"))
        assertEquals(UdpReport.Nat.FULL, nat("same", "open"))
        assertEquals(UdpReport.Nat.ADDRESS, nat("same", "address"))
        assertEquals(UdpReport.Nat.PORT, nat("same", "port"))
        assertEquals(UdpReport.Nat.UNKNOWN, nat("", "open"))
    }

    @Test fun ownServersAreCheckedBeforeUse() {
        assertEquals("https://speed.example/down?size=1", MeasureEndpoints.speedUrl("  https://speed.example/down?size=1 "))
        assertEquals("http://192.0.2.4:8080/up", MeasureEndpoints.speedUrl("http://192.0.2.4:8080/up"))
        listOf("", "speed.example", "ftp://speed.example/a", "https://user:secret@speed.example/", "https://speed.example/#a", "https://a b/")
            .forEach { assertNull(it, MeasureEndpoints.speedUrl(it)) }
        assertEquals("stun.example:3478", MeasureEndpoints.stunServer("stun.example"))
        assertEquals("stun.example:19302", MeasureEndpoints.stunServer("stun:stun.example:19302"))
        assertEquals("[2001:db8::1]:3478", MeasureEndpoints.stunServer("[2001:db8::1]"))
        assertEquals("[2001:db8::1]:5349", MeasureEndpoints.stunServer("[2001:db8::1]:5349"))
        listOf("", "https://stun.example", "stun.example/path").forEach { assertNull(it, MeasureEndpoints.stunServer(it)) }
    }


    @Test fun customSpeedUrlRejectsOutOfRangeAndEmptyExplicitPorts() {
        for (bad in listOf("https://example.com:0/x", "https://example.com:65536/x", "https://example.com:/x",
            "http://[2001:db8::1]:65536/x")) assertNull(bad, MeasureEndpoints.speedUrl(bad))
        for (good in listOf("https://example.com/x", "https://example.com:1/x", "https://example.com:65535/x",
            "http://[2001:db8::1]/x", "http://[2001:db8::1]:8080/x")) assertEquals(good, MeasureEndpoints.speedUrl(good))
    }

}
