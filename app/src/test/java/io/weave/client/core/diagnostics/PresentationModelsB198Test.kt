package io.weave.client.core.diagnostics

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Source-only integration fixture; run in testDebugUnitTest, independent of device/network. */
class PresentationModelsB198Test {
    private fun report(total: Int, failed: Int, ms: Long) = LatencyReport(emptyList(),
        List(total) { i -> LatencySample(1, ms, if (i < failed) FailureReason.TIMEOUT else null) })
    @Test fun exactReliabilityOrdersRoundedPercentageTies() {
        val better = report(7, 2, 100)
        val worse = report(17, 5, 1)
        assertEquals(29, better.failurePercent)
        assertEquals(29, worse.failurePercent)
        assertTrue(LatencyReport.BEST_FIRST.compare(better, worse) < 0)
        assertTrue(LatencyReport.BEST_FIRST.compare(report(3,1,5),report(6,2,10)) < 0)
        assertEquals(0, LatencyReport.BEST_FIRST.compare(report(0,0,0),report(20,20,0)))
    }
    @Test fun ruleLabelTruncationKeepsCompleteCodePointAndSeparator() {
        val label = connectionRuleLabel("RuleSet", "a".repeat(149) + "🙂tail")
        assertEquals(159, label.length)
        assertFalse(Character.isHighSurrogate(label.last()))
        assertEquals("x".repeat(157), connectionRuleLabel("x".repeat(157), "y"))
        assertEquals("a".repeat(159), connectionRuleLabel("", "a".repeat(159) + "🙂"))
        assertEquals("RuleSet · 常用🙂", connectionRuleLabel("RuleSet", "常用🙂"))
    }
    @Test fun latencyStatisticsPreserveNullsExtremesAndFailureGaps() {
        val samples = listOf(LatencySample(1, 100, null), LatencySample(1, 0, FailureReason.TIMEOUT),
            LatencySample(1, 140, null), LatencySample(1, 110, null))
        val a = LatencyReport(emptyList(), samples)
        assertEquals(3, a.succeeded); assertEquals(25, a.failurePercent)
        assertEquals(110L, a.medianMs); assertEquals(35L, a.jitterMs)
        assertEquals(FailureReason.TIMEOUT, a.reason)
        val extreme = LatencyReport(emptyList(), listOf(LatencySample(1,Long.MAX_VALUE,null),
            LatencySample(1,0,null), LatencySample(1,Long.MAX_VALUE,null)))
        assertEquals(Long.MAX_VALUE, extreme.medianMs)
        assertEquals(Long.MAX_VALUE, extreme.jitterMs)
        assertNull(LatencyReport(emptyList(), emptyList()).medianMs)
        assertNull(report(1,0,0).jitterMs)
    }
    @Test fun historyRetainPreservesNewestCapAndFirstDuplicate() {
        val today = 20000L
        val consent = TrafficConsent(UUID(1L,2L), 30, true)
        val route = TrafficKey(EvidenceAxis.ROUTE, EvidenceRoute.DIRECT.name)
        val keys = List(160) { i -> TrafficKey(EvidenceAxis.NODE,
            UUID.nameUUIDFromBytes(("fixture-node"+i).toByteArray()).toString()) }
        fun row(day:Long,key:TrafficKey,n:Long) = TrafficDay(day,key,TrafficCount(n,n,1))
        val rows = buildList {
            for (day in (today-29)..today) {
                add(row(day,route,1)); add(row(day,route,9999))
                for (key in keys) add(row(day,key,2))
            }
            add(row(today-30,route,3)); add(row(today+1,route,3)); add(row(today,route,-1))
        }
        val h = TrafficHistory(consent, rows)
        val result = TrafficHistoryCodec.retain(h,today)
        var nodeRows=0
        val expected=rows.filter { it.epochDay in today-29..today && it.key.valid() &&
            it.count.up>=0&&it.count.down>=0&&it.count.appearances>=0 }
            .distinctBy { it.epochDay to it.key }.sortedByDescending { it.epochDay }
            .filter { it.key.axis!=EvidenceAxis.NODE || ++nodeRows<=3600 }
        assertEquals(expected,result.days)
        assertEquals(3600,result.days.count { it.key.axis == EvidenceAxis.NODE })
        val hidden=TrafficHistoryCodec.retain(h.copy(consent=consent.copy(nodes=false)),today)
        assertEquals(expected.filter {it.key.axis != EvidenceAxis.NODE},hidden.days)
    }
}

