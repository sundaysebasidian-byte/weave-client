package io.weave.client.core.quality

import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.ProxyNode
import io.weave.client.ui.parseLimit
import io.weave.client.ui.percent
import java.io.File
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NodeReportTest {
    @get:Rule val temp = TemporaryFolder()
    private val day = 22_000L
    private val time = 2_000_000_000_000L
    private val a = ProxyNode("a", "Fixture A", "", "sub", "http", null)
    private val b = ProxyNode("b", "Fixture B", "", "sub", "http", null)
    private var tick = 0L

    private fun ProbeHistory.add(on: Long, node: ProxyNode, latency: Int?, good: Int = if (latency == null) 0 else 3) {
        record(consent()!!.token, on, day, time - ++tick, "sub",
            listOf(NodeHealthSnapshot(node.name, node.protocol, latency, samples = 3, successfulSamples = good)), listOf(a, b))
    }

    @Test fun aMonthIsKeptOnlyWhenChosenAndOldChoicesStillRead() {
        val store = ProbeHistory(File(temp.root, "x"))
        assertNull(store.report(day, time, 7, listOf(a)))
        for (days in listOf(1, 7, ProbeHistory.MONTH)) {
            store.configure(days, day)
            assertEquals(days, ProbeHistory(File(temp.root, "x")).consent()!!.days)
        }
        store.add(day - 30, a, 20)
        assertTrue(File(temp.root, "x/day-${day - 30}").exists())
        store.configure(7, day)
        assertFalse(File(temp.root, "x/day-${day - 30}").exists())
        File(temp.root, "x/consent").let { it.writeText(it.readText().dropLast(1) + "30") }
        assertNull(store.consent())
    }

    @Test fun steadyNodesComeFirstAndThePreviousWeekIsCompared() {
        val store = ProbeHistory(File(temp.root, "x")).apply { configure(ProbeHistory.MONTH, day) }
        listOf(100, 110, 120, 130, 500).forEachIndexed { i, ms -> store.add(day - i, a, ms) }
        repeat(3) { store.add(day - it, b, 10, good = 1) }
        repeat(3) { store.add(day - 7 - it, a, 200, good = 2) }
        store.add(day - 14, a, 9_000)
        val report = store.report(day, time, NodeReport.WEEK_DAYS, listOf(b, a))!!
        assertEquals(listOf("a", "b"), report.rows.map { it.node.id })
        assertEquals(5, report.measuredDays)
        val first = report.rows[0]
        assertEquals(1.0, first.rate, 0.0)
        assertEquals(120, first.median)
        assertEquals(30, first.spread)
        assertEquals(2.0 / 3, first.previousRate!!, 1e-9)
        assertEquals(200, first.previousMedian)
        assertEquals(0, first.poorDays)
        assertEquals(3, report.rows[1].poorDays)
        assertNull(report.rows[1].previousRate)
        assertNull(report.rows[1].spread)
    }

    @Test fun oneLuckyCheckNeverRanksFirstAndAShortHistoryIsStated() {
        val store = ProbeHistory(File(temp.root, "x")).apply { configure(7, day) }
        store.add(day, a, 5)
        repeat(3) { store.add(day, b, 90, good = 2) }
        val report = store.report(day, time, NodeReport.MONTH_DAYS, listOf(a, b))!!
        assertEquals(7, report.keptDays)
        assertEquals(listOf("b", "a"), report.rows.map { it.node.id })
        assertFalse(report.rows[1].enough)
        assertTrue(store.report(day, time, 7, emptyList())!!.rows.isEmpty())
    }

    @Test fun dailyRatesUseAttemptsAndLeaveUnrecordedDaysEmptyAcrossWindows() {
        val store = ProbeHistory(File(temp.root, "history")).apply { configure(7, day) }
        store.add(day, a, 100, 2)
        store.add(day, a, null)
        store.add(day - 2, a, null)
        store.add(day - 6, a, 80)
        val week = store.report(day, time, 7, listOf(a))!!.rows.single()
        assertEquals(listOf(1.0, null, null, null, 0.0, null, 1.0 / 3), week.dailyRates)
        val month = store.report(day, time, 30, listOf(a))!!.rows.single()
        assertEquals(List<Double?>(23) { null } + week.dailyRates, month.dailyRates)
        assertEquals(2, month.poorDays)
    }

    @Test fun dailyRatesHandleEmptyZeroAndLargeWeightedSamplesWithoutOverflow() {
        val tally = NodeReport.Tally()
        assertEquals(List<Double?>(7) { null }, tally.dailyRates(day, 7))
        tally.add(day, 0, 0, null)
        assertNull(tally.dailyRates(day, 1).single())
        repeat(4096) { tally.add(day, Int.MAX_VALUE, if (it % 2 == 0) Int.MAX_VALUE else 0, Int.MAX_VALUE) }
        val row = tally.row(a, null, day, 7)
        assertEquals(0.5, row.rate, 0.0)
        assertEquals(0.5, row.dailyRates.last()!!, 0.0)
        assertEquals(Int.MAX_VALUE, row.median)
        tally.add(Long.MAX_VALUE, 1, 1, 1)
        assertEquals(listOf(null, null), tally.dailyRates(Long.MIN_VALUE, 2))
    }

    @Test fun numbersAreReadAndRoundedCarefully() {
        assertEquals(0L, parseLimit(" "))
        assertEquals(500L shl 20, parseLimit("500"))
        listOf("0", "-1", "1.5", "x", "9999999999999").forEach { assertNull(parseLimit(it)) }
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ROOT)
            assertEquals("99.9%", percent(0.9999))
            assertEquals("100%", percent(1.0))
            assertEquals("80%", percent(0.8))
        } finally { Locale.setDefault(old) }
    }
}
