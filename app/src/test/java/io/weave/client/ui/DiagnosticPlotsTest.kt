package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.DiagnosisStep
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.core.diagnostics.LatencyReport
import io.weave.client.core.diagnostics.LatencySample
import io.weave.client.core.diagnostics.RecordedQuery
import io.weave.client.core.diagnostics.RecordedRequest
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.fixedDarkMode
import io.weave.client.ui.theme.materialColors
import io.weave.client.ui.theme.paletteTokens
import org.junit.Assert.*
import org.junit.Test

class DiagnosticPlotsTest {
    private fun socket(i: Int, exit: String, bytes: Long = 1) = CoreConnection(
        "s$i", i, "", "tcp", "n$i.example.com:443", "Match", listOf(exit, "DEFAULT"),
        bytes, 0, "2026-01-01T00:00:00Z", hasMeasuredCounters = true, observedTerminal = exit,
    )

    @Test fun zeroAndUnmeasuredTrafficHaveNoFlows() {
        assertTrue(trafficFlow(emptyList()).bands.isEmpty())
        val row = socket(1, "DIRECT", 0)
        assertTrue(trafficFlow(listOf(row, row.copy(downloadBytes = 10, hasMeasuredCounters = false))).bands.isEmpty())
        val full = row.copy(uploadBytes = Long.MAX_VALUE, downloadBytes = 1)
        val band = trafficFlow(listOf(full, full)).bands.single()
        assertEquals(Long.MAX_VALUE, band.bytes)
        assertEquals(26f, band.exitY, 0f)
        assertEquals(26f, band.appY, 0f)
        assertEquals(14f, band.width, 0f)
        assertEquals("n1.example.com", connectionHost(row.destination))
        assertEquals("[2001:db8::1]", connectionHost("[2001:db8::1]:443"))
        assertEquals("2001:db8::1", connectionHost("2001:db8::1"))
    }

    @Test fun flowLimitsRetainDirectAndBlockAndFiltersPartitionTheSnapshot() {
        val rows = List(4096) { i -> socket(i % 101, "weave:12345678:line${i % 13}", i.toLong()) } +
            socket(-1, "WEAVE-DIRECT") + socket(1, "REJECT-DROP", 0) + socket(3, "DIRECT")
        val flow = trafficFlow(rows)
        assertEquals(5, flow.apps.size)
        assertEquals(4, flow.exits.size)
        assertTrue(OTHER_APPS in flow.apps && FlowExit.Other in flow.exits)
        assertTrue(FlowExit.of("DIRECT") in flow.exits)
        assertTrue(FlowExit.of("REJECT") in flow.exits)
        assertEquals(rows.sumOf { it.trafficBytes }, flow.bands.sumOf { it.bytes })
        assertTrue(flow.bands.all { it.width in 2f..24f })
        assertEquals(flow.apps, trafficFlow(rows.reversed()).apps)
        for (selections in listOf(flow.apps.map { FlowSelection(app = it) }, flow.exits.map { FlowSelection(exit = it) })) {
            val filters = selections.map { checkNotNull(flow.filter(it)) }
            assertTrue(rows.all { row -> filters.count { it.matches(row) } == 1 })
        }
        val direct = SocketOptions(flow = flow.filter(FlowSelection(exit = FlowExit.of("DIRECT"))))
        assertEquals(listOf("s-1", "s3"), direct.project(rows, "", emptyMap()) {}.map { it.id })
        assertNull(flow.filter(FlowSelection(app = 9999)))
    }

    @Test fun flowCapsBandsAfterGroupingAndCentersTheCappedStackOnItsExit() {
        val heavy = socket(1, "West", 9)
        val light = socket(2, "West", 1)
        assertEquals(14f, trafficFlow(listOf(heavy, heavy)).bands.single().width, 0f)
        val (first, second) = trafficFlow(listOf(heavy, light)).bands
        assertEquals(24f, first.width, 0f)
        assertEquals(4.8f, second.width, 0.0001f)
        assertEquals(first.exitY + first.width / 2, second.exitY - second.width / 2, 0.0001f)
        assertEquals(52f, (first.exitY - first.width / 2 + second.exitY + second.width / 2) / 2, 0.0001f)
        val equal = trafficFlow(listOf(heavy, heavy.copy(uid = 2)))
        assertEquals(listOf(16f, 16f), equal.bands.map { it.width })
    }

    @Test fun connectionSheetKeepsTheRuleAndOnlyDropsTheExactTitleHost() {
        val host = connectionHost("video.example.com:443")
        assertEquals("Domain", detailRule("Domain · VIDEO.EXAMPLE.COM.", host))
        assertEquals("", detailRule(host, host))
        assertEquals("DomainSuffix · example.com", detailRule("DomainSuffix · example.com", host))
        assertEquals("Match", detailRule("Match", host))
        assertEquals("Match", detailRule("Match", ""))
    }

    @Test fun flowUsesOldestSocketToAvoidMisattributionAndCombinesUnknownOwners() {
        val row = socket(1, "DIRECT")
        val old = row.copy(startedAt = "")
        val flow = trafficFlow(listOf(row, old, socket(-1, "DIRECT"), socket(0, "DIRECT")))
        assertSame(old, flow.owners[1])
        assertEquals(listOf(0, 1), flow.apps)
        assertEquals(2L, flow.bands.single { it.app == 0 }.bytes)
        assertEquals(0f, visualX(1f, true), 0f)
    }

    @Test fun proxySlotsFollowFirstObservationAcrossBothToolsAndResetWithTheSession() {
        val rows = listOf(socket(1, "DIRECT"), socket(2, "West", 2), socket(3, "REJECT"), socket(4, "East", 500))
        val flow = trafficFlow(rows)
        assertEquals("East", flow.exits.first().name)
        val live = assignProxySlots(emptyMap(), flow.observedExits)
        assertEquals(mapOf("West" to 0, "East" to 1), live)
        val records = listOf(null, "", "East", "North", "South", "REJECT-DROP", "West", "Fifth").map(FlowExit::of)
        val combined = assignProxySlots(live, records)
        assertEquals(mapOf("West" to 0, "East" to 1, "North" to 2, "South" to 3, "Fifth" to 0), combined)
        assertEquals(2, live.size)
        assertSame(combined, assignProxySlots(combined, flow.exits.reversed() + FlowExit.Other))
        val next = ExitSlots()
        next.observe(records)
        assertEquals(0, next.indices["East"])
        assertEquals(3, next.indices["West"])
        val many = assignProxySlots(emptyMap(), List(4096) { FlowExit.of("Exit $it") })
        assertEquals(4096, many.size)
        assertEquals(3, many["Exit 4095"])
    }

    @Test fun proxyColorsStayDistinctOnEveryResolvedTheme() {
        for (systemDark in listOf(false, true)) for (choice in WeavePalette.entries) {
            val palette = choice.resolve(systemDark)
            val dark = palette.fixedDarkMode ?: systemDark
            val scheme = materialColors(paletteTokens(palette, dark), dark, palette.forceDark,
                palette == WeavePalette.MINIMAL_LIGHT, palette == WeavePalette.MINIMAL_WHITE_GREEN,
                palette == WeavePalette.MINIMAL_PAPER)
            val colors = proxyColors(scheme)
            assertEquals(scheme.primary, colors.first())
            assertEquals(scheme.tertiary, colors[1])
            assertEquals(4, colors.size)
            val swatches = colors + scheme.surface
            for (i in colors.indices) for (j in i + 1 until swatches.size) {
                val a = swatches[i]
                val b = swatches[j]
                val difference = maxOf(kotlin.math.abs(a.red - b.red), kotlin.math.abs(a.green - b.green),
                    kotlin.math.abs(a.blue - b.blue))
                assertTrue("$palette dark=$dark, swatches $i and $j: $difference", difference >= 0.12f)
            }
        }
    }

    @Test fun onlyFailedOrUnansweredRequestsCountAsFailures() {
        val row = RecordedRequest(1, 1000, 8, 2, "tcp", "test.example.com", 443, 0, "", "Match",
            listOf("DIRECT"), 10, 10, RecordedRequest.Outcome.CLOSED, null)
        val rejected = row.copy(outcome = RecordedRequest.Outcome.REJECTED, reason = FailureReason.REJECTED, download = 0)
        val unanswered = row.copy(download = 0)
        val failed = row.copy(outcome = RecordedRequest.Outcome.FAILED)
        val rows = listOf(row, rejected, rejected.copy(reason = FailureReason.CONTROL), unanswered,
            unanswered.copy(network = "udp"), unanswered.copy(upload = 0), failed)
        assertEquals(listOf(unanswered, failed), rows.filter { it.failed })
        assertEquals(2, recordPlot(rows, 24, false, { it.at }, { it.failed }).bins.single()!!.failures)
    }

    @Test fun dnsEmptyWithoutReasonRemainsFilterableButDoesNotCountAsFailure() {
        val empty = RecordedQuery(1, 1000, 10, "test.example.com", "AAAA", RecordedQuery.Source.UPSTREAM, "", "udp",
            emptyList(), RecordedQuery.Outcome.EMPTY, null)
        val answer = empty.copy(outcome = RecordedQuery.Outcome.ANSWERED, answers = listOf("2001:db8::1"))
        val missing = empty.copy(reason = FailureReason.NXDOMAIN)
        val failed = empty.copy(outcome = RecordedQuery.Outcome.FAILED)
        val rows = listOf(answer, empty, missing, failed)
        assertEquals(listOf(empty, missing, failed), rows.filter { it.inFailureFilter })
        assertEquals(listOf(missing, failed), rows.filter { it.failed })
        val bin = recordPlot(rows.filter { it.inFailureFilter }, 32, true, { it.at }, { it.failed }).bins.single()
        assertEquals(TimeBin(1000, 0, 3, 2), bin)
    }

    @Test fun onlyTimedUpstreamQueriesContributeToTheDnsScale() {
        val query = RecordedQuery(1, 1000, 8, "test.example.com", "A", RecordedQuery.Source.UPSTREAM, "", "udp",
            listOf("192.0.2.1"), RecordedQuery.Outcome.ANSWERED, null)
        assertEquals(8L, query.timedMs)
        assertNull(query.copy(elapsedMs = 0).timedMs)
        for (source in listOf(RecordedQuery.Source.CACHE, RecordedQuery.Source.FAKE_IP, RecordedQuery.Source.HOSTS)) {
            val local = query.copy(source = source, elapsedMs = Long.MAX_VALUE)
            assertNull(local.timedMs)
            assertTrue(timeline(local.at, local.timedMs, 0, true, 8).dot)
        }
    }

    @Test fun minuteAndDnsTracksClampDialFadeAcrossMinutesAndMirror() {
        val request = timeline(15_000, 30_000, 15_000, false)
        assertEquals(Timeline(0.25f, 0.5f, 0.75f, false, false), request)
        assertEquals(Timeline(0.75f, 0.5f, 0.25f, false, false), timeline(15_000, 30_000, 15_000, true))
        assertFalse(timeline(59_999, 1, 2, false).continues)
        val overflow = timeline(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, true)
        assertTrue(overflow.continues)
        assertEquals(0f, overflow.end, 0f)
        assertEquals(overflow.end, overflow.dial, 0f)
        assertTrue(timeline(1, null, 0, false, 0).dot)
        assertEquals(Timeline(0f, 0f, 0f, false, false), timeline(0, 0, 0, false, 0))
        assertEquals(0.75f, timeline(15, 25, 0, true, 100).end, 0f)
    }

    @Test fun histogramUsesTimeAndReturnsListIndicesIncludingMinuteHeadings() {
        fun plot(times: List<Long>, rtl: Boolean = false) = recordPlot(times, 4, rtl, { it }, { it % 2 == 0L })
        assertTrue(plot(emptyList()).bins.isEmpty())
        assertEquals(TimeBin(0, 0, 1, 1), plot(listOf(0)).bins.single())
        assertEquals(4096, plot(List(4096) { 0 }).bins.single()!!.failures)
        val times = listOf(0L, 5_000, 60_001, 120_000)
        val chart = plot(times)
        assertEquals(listOf(2L, 1L, 0L), chart.minutes.map { it.minute })
        assertEquals(TimeBin(5_000, 4, 2, 2), chart.bins.first())
        assertNull(chart.bins[1])
        assertEquals(2, chart.bins[2]!!.index)
        assertEquals(0, chart.bins.last()!!.index)
        assertEquals(chart.bins.reversed(), plot(times, true).bins)
        assertEquals(2, plot(listOf(Long.MAX_VALUE - 1, Long.MAX_VALUE)).bins.first()!!.index)
        assertEquals(2, plot(listOf(Long.MIN_VALUE, Long.MAX_VALUE)).bins.filterNotNull().size)
    }

    @Test fun histogramTapFindsClosestOccupiedCenterAcrossGapsAndMirrorsTies() {
        val first = TimeBin(0, 8, 1, 0)
        val last = TimeBin(Long.MAX_VALUE, 0, 2, 1)
        val bins = listOf(first, null, null, null, null, last)
        assertNull(nearestRecordBin(emptyList(), 0.5f))
        assertNull(nearestRecordBin(listOf(null, null), 0f))
        assertNull(nearestRecordBin(bins, Float.NaN))
        assertSame(first, nearestRecordBin(listOf(first), 0.95f))
        assertSame(first, nearestRecordBin(bins, -1f))
        assertSame(last, nearestRecordBin(bins, 1.1f))
        assertSame(first, nearestRecordBin(bins, 0.49f))
        assertSame(last, nearestRecordBin(bins, 0.5f))
        for (i in 0..100) {
            val x = i / 100f
            assertEquals(nearestRecordBin(bins, x), nearestRecordBin(bins.reversed(), 1f - x))
        }
        val times = List(4096) { it.toLong() }
        for (width in 24..32) {
            val plot = recordPlot(times, width, false, { it }, { false })
            assertEquals(width, plot.bins.size)
            plot.bins.forEachIndexed { i, bin ->
                assertSame(bin, nearestRecordBin(plot.bins, (i + 0.5f) / width))
            }
        }
    }

    @Test fun axesAreMonotoneAtExtremesAndDoNotCrowdOrdinarySamples() {
        for (data in listOf(emptyList(), listOf(0L), List(4000) { 0L }, listOf(214L),
            listOf(Long.MAX_VALUE), listOf(200L, Long.MAX_VALUE), listOf(10L, 20L, 30L))) {
            val axis = latencyAxis(data)
            assertTrue(axis.ticks.zipWithNext().all { (a, b) -> a < b })
            assertTrue(axis.ticks.last() >= (data.maxOrNull() ?: 0L))
            for (ms in data) {
                assertTrue(axis.position(ms, false) in 0f..1f)
                assertEquals(1f, axis.position(ms, false) + axis.position(ms, true), 0.00001f)
            }
        }
        val axis = latencyAxis(listOf(100, 200, 30_000))
        assertTrue(axis.broken)
        assertTrue(axis.position(200, false) - axis.position(100, false) > 0.2f)
        val report = LatencyReport(emptyList(), listOf(0L, Long.MAX_VALUE).map { LatencySample(0, it, null) })
        assertEquals(Long.MAX_VALUE / 2, report.medianMs)
        assertEquals(Long.MAX_VALUE, report.jitterMs)
    }

    @Test fun weeklyAndSplitMonthlyCellsMirrorWithinEachRow() {
        for (columns in listOf(7, 15, 30)) {
            val ltr = (0 until columns).map { dayCenter(it, columns, false) }
            val rtl = (0 until columns).map { dayCenter(it, columns, true) }
            assertTrue(ltr.zipWithNext().all { (a, b) -> a < b })
            ltr.forEachIndexed { i, x -> assertEquals(x, rtl[columns - 1 - i], 0.00001f) }
        }
        assertEquals(dayCenter(0, 15, true), dayCenter(15, 15, true), 0f)
        assertEquals(dayCenter(14, 15, false), dayCenter(29, 15, false), 0f)
    }

    @Test fun delayBucketsAreSharedByDotsAndNodeDetailsRegardlessOfLoss() {
        for ((ms, tone) in listOf(0 to WeaveStatusTone.POSITIVE, 199 to WeaveStatusTone.POSITIVE,
            200 to WeaveStatusTone.CAUTION, 214 to WeaveStatusTone.CAUTION, 499 to WeaveStatusTone.CAUTION,
            500 to WeaveStatusTone.CRITICAL, Int.MAX_VALUE to WeaveStatusTone.CRITICAL)) {
            assertEquals(tone, latencyTone(ms.toLong()))
            assertEquals(tone, nodeHealthTone(NodeHealthSnapshot("Example", "http", ms, packetLossPercent = 10), true))
        }
        val slow = DiagnosisStep(DiagnosisStep.State.OK, 214)
        assertEquals(WeaveStatusTone.CAUTION, stepReadingTone(slow))
        assertEquals(WeaveStatusTone.POSITIVE, stepTone(slow))
        assertEquals(WeaveStatusTone.CRITICAL, stepReadingTone(DiagnosisStep(DiagnosisStep.State.FAILED, 10)))
        assertEquals(WeaveStatusTone.NEUTRAL, nodeHealthTone(null, false))
        assertEquals(WeaveStatusTone.CRITICAL, nodeHealthTone(NodeHealthSnapshot("Example", "http", null), true))
    }
}
