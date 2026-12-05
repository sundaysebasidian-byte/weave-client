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
    )

    @Test fun routeKindPrefersObservedTerminalAndFallsBackToChain() {
        assertEquals(ConnectionRouteKind.DIRECT, connectionRouteKind(connection("a", terminal = "DIRECT")))
        assertEquals(ConnectionRouteKind.REJECT, connectionRouteKind(connection("b", chain = listOf("REJECT"))))
        assertEquals(ConnectionRouteKind.PROXY, connectionRouteKind(connection("c", chain = listOf("Tokyo 01"))))
        assertEquals(ConnectionRouteKind.UNKNOWN, connectionRouteKind(connection("d", chain = emptyList())))
        assertEquals(ConnectionRouteKind.UNKNOWN, connectionRouteKind(connection("e", chain = listOf(" "))))
    }

    @Test fun routeCountsKeepEnumOrderAndOmitEmptyKinds() {
        val counts = connectionRouteCounts(
            listOf(
                connection("1", terminal = "DIRECT"),
                connection("2", chain = listOf("Node")),
                connection("3", terminal = "WEAVE-DIRECT"),
            ),
        )
        assertEquals(listOf(ConnectionRouteKind.PROXY to 1, ConnectionRouteKind.DIRECT to 2), counts)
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
            logLevelCounts(listOf("error", "info", "trace", "info"), order),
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
