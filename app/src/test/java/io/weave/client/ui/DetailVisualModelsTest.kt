package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.RemoteRuleSet
import io.weave.client.routing.RuleSetBehavior
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailVisualModelsTest {
    private fun connection(
        id: String,
        uid: Int = 10_000,
        process: String = "",
        chain: List<String> = listOf("Node A"),
        up: Long = 0L,
        down: Long = 0L,
        terminal: String? = null,
        measured: Boolean = true,
    ) = CoreConnection(
        id = id,
        uid = uid,
        process = process,
        network = "tcp",
        destination = "example.com:443",
        rule = "Match",
        chain = chain,
        uploadBytes = up,
        downloadBytes = down,
        startedAt = "",
        observedTerminal = terminal,
        hasMeasuredUpload = measured,
        hasMeasuredDownload = measured,
    )

    @Test fun routeKindUsesOnlyKnownObservedTerminal() {
        assertEquals(ConnectionRouteKind.DIRECT, connectionRouteKind(connection("a", terminal = "DIRECT")))
        assertEquals(ConnectionRouteKind.REJECT, connectionRouteKind(connection("b", terminal = "REJECT")))
        assertEquals(ConnectionRouteKind.UNKNOWN, connectionRouteKind(connection("c", terminal = "Tokyo 01")))
        assertEquals(ConnectionRouteKind.UNKNOWN, connectionRouteKind(connection("d", chain = emptyList())))
        assertEquals(ConnectionRouteKind.UNKNOWN, connectionRouteKind(connection("e", chain = listOf("DIRECT"))))
    }

    @Test fun routeCountsKeepEnumOrderAndOmitEmptyKinds() {
        val counts = connectionRouteCounts(
            listOf(
                connection("1", terminal = "DIRECT"),
                connection("2", chain = listOf("Node")),
                connection("3", terminal = "WEAVE-DIRECT"),
            ),
        )
        assertEquals(listOf(ConnectionRouteKind.DIRECT to 2, ConnectionRouteKind.UNKNOWN to 1), counts)
        assertTrue(connectionRouteCounts(emptyList()).isEmpty())
    }

    @Test fun leadersGroupByOwnerSkipIdleRowsAndSaturate() {
        val rows = listOf(
            connection("1", uid = 1, up = 10, down = 20),
            connection("2", uid = 1, up = 5),
            connection("3", uid = 2, down = 100),
            connection("4", uid = -1, process = "dnsd", up = 1),
            connection("5", uid = 3),
            connection("6", uid = 4, up = Long.MAX_VALUE, down = 1),
            connection("7", uid = 5, up = Long.MAX_VALUE, measured = false),
        )
        val leaders = connectionTrafficLeaders(rows, label = { "app-${it.uid}" }, limit = 3)
        assertEquals(listOf("uid:4", "uid:2", "uid:1"), leaders.map { it.key })
        assertEquals(Long.MAX_VALUE, leaders[0].bytes)
        assertEquals(35L, leaders[2].bytes)
        assertEquals("process:dnsd", connectionTrafficLeaders(rows.subList(3, 5), { it.process }).single().key)
        assertTrue(connectionTrafficLeaders(rows, { "" }, limit = 0).isEmpty())
    }

    @Test fun throughputClaimsNothingForResetOrZeroInterval() {
        assertEquals(1_000L, throughputPerSecond(0L, 2_000L, 2_000L))
        assertNull(throughputPerSecond(500L, 100L, 1_000L))
        assertNull(throughputPerSecond(0L, 100L, 0L))
        assertTrue(throughputPerSecond(0L, Long.MAX_VALUE, 1_000L)!! > 0L)
    }

    @Test fun ratesKeepPrecisionWhenOnlyIntermediateProductOverflows() {
        assertEquals(Long.MAX_VALUE, throughputPerSecond(0, Long.MAX_VALUE, 1_000))
        assertEquals(Long.MAX_VALUE / 2, throughputPerSecond(0, Long.MAX_VALUE, 2_000))
        assertEquals(Long.MAX_VALUE, throughputPerSecond(0, Long.MAX_VALUE, 3))
        assertNull(throughputPerSecond(-1, 0, 1_000))
    }

    @Test fun numericProcessNameNeverMergesWithAnEqualUid() {
        val leaders = connectionTrafficLeaders(listOf(
            connection("uid", uid = 42, up = 3),
            connection("process", uid = -1, process = "42", down = 3),
        ), { it.id })
        assertEquals(listOf(TrafficLeader("process:42", "process", 3), TrafficLeader("uid:42", "uid", 3)), leaders)
    }

    @Test fun topOwnersMatchFullSortAndResolveOnlyDisplayedFirstLabels() {
        val rnd = kotlin.random.Random(913)
        repeat(45) {
            val rows = List(500) { index ->
                connection("row-$index", uid = rnd.nextInt(120), up = rnd.nextLong(8),
                    measured = rnd.nextBoolean())
            }
            val ranked = rows.filter { it.hasMeasuredCounters && it.uploadBytes > 0 }.groupBy { "uid:${it.uid}" }
                .map { (key, group) -> TrafficLeader(key, group.first().id, group.sumOf { it.uploadBytes }) }
                .sortedWith(compareByDescending<TrafficLeader> { it.bytes }.thenBy { it.key })
            for (limit in listOf(0, 1, 3, 15, 120, Int.MAX_VALUE)) {
                var labels = 0
                val result = connectionTrafficLeaders(rows, { labels++; it.id }, limit)
                assertEquals(ranked.take(limit), result)
                assertEquals(result.size, labels)
            }
        }
    }

    @Test fun liveRateAndHistoryDoNotSurvivePollingGapsOrCounterReset() {
        val history = ConnectionRateHistory()
        assertNull(history.record(100, 200, 0))
        assertEquals(ConnectionRateDisplay(50L to 100L, listOf(150L)), history.record(200, 400, 2_000))

        history.reset()
        assertNull(history.record(1_200, 2_400, 60_000))
        assertEquals(ConnectionRateDisplay(10L to 20L, listOf(30L)), history.record(1_220, 2_440, 62_000))
        assertNull(history.record(1, 2_500, 64_000))
        assertEquals(ConnectionRateDisplay(20L to 30L, listOf(50L)), history.record(41, 2_560, 66_000))
    }

    @Test fun missingControllerTotalBreaksTheChartInsteadOfCreatingAFalseSpike() {
        val rates = ConnectionRateHistory()
        assertNull(rates.record(500, 600, 0))
        assertEquals(50L to 100L, rates.record(600, 800, 2_000)?.current)
        assertNull(rates.record(700, null, 4_000))
        assertNull(rates.record(800, 1_100, 6_000))
        assertEquals(listOf(75L), rates.record(850, 1_200, 8_000)?.samples)
    }

    @Test fun prolongedUiStallDropsStaleRateAndResumesFromFreshBaseline() {
        val history = ConnectionRateHistory()
        assertNull(history.record(0, 0, 1000))
        assertEquals(1000L to 0L, history.record(2000, 0, 3000)?.current)
        assertNull(history.record(2_000_000, 200_000, 13_000))
        assertEquals(ConnectionRateDisplay(5L to 10L, listOf(15L)),
            history.record(2_000_010, 200_020, 15_000))
    }

    @Test fun boundedHistoryDropsOldestSamples() {
        assertEquals(listOf(1), emptyList<Int>().appendBounded(1, 3))
        assertEquals(listOf(2, 3, 4), listOf(1, 2, 3).appendBounded(4, 3))
        assertEquals(listOf(5), listOf(1, 2, 3).appendBounded(5, 1))
        assertTrue(listOf(1).appendBounded(2, 0).isEmpty())
    }

    @Test fun logLevelsFollowGivenOrderAndIgnoreUnknownLevels() {
        val order = listOf("debug", "info", "warning", "error")
        assertEquals(
            listOf("info" to 2, "error" to 1),
            logLevelCounts(listOf("error", "info", "trace", "info"), order) { it },
        )
    }

    @Test fun passphraseGaugeRewardsLengthAndVariety() {
        assertEquals(0, passphraseStrength("", 8))
        assertEquals(1, passphraseStrength("short", 8))
        assertEquals(2, passphraseStrength("abcdefgh", 8))
        assertEquals(3, passphraseStrength("abcdefgh1234", 8))
        assertEquals(4, passphraseStrength("Abcdefgh1234-xyz", 8))
        assertEquals(2, passphraseStrength("aaaaaaaaaaaaaaaaaaaa", 8))
    }

    @Test fun ruleSetEntriesCountOnlyEnabledSetsPerAction() {
        fun set(action: LocalRuleAction, entries: Int, enabled: Boolean = true) = RemoteRuleSet(
            name = "s",
            url = "https://example.com/s.list",
            behavior = RuleSetBehavior.DOMAIN,
            action = action,
            enabled = enabled,
            entryCount = entries,
        )
        val entries = ruleSetActionEntries(
            listOf(
                set(LocalRuleAction.REJECT, 30),
                set(LocalRuleAction.DIRECT, 10),
                set(LocalRuleAction.REJECT, 5),
                set(LocalRuleAction.DEFAULT, 99, enabled = false),
                set(LocalRuleAction.DEFAULT, 0),
            ),
        )
        assertEquals(listOf(LocalRuleAction.DIRECT to 10L, LocalRuleAction.REJECT to 35L), entries)
    }
}
