package io.weave.client.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeHealthBudgetTest {
    /** Worst case in the core: ten nodes at a time, each using its whole five-second timeout. */
    private fun slowestGroup(nodes: Int) = (nodes + 9) / 10 * 5_000L

    @Test fun roundOutlastsAGroupOfUnreachableNodes() {
        // 132 nodes, 70 of them dead, is a recorded device case that a fixed limit could never pass.
        for (nodes in listOf(1, 10, 11, 30, 80, 132, 200)) {
            assertTrue("$nodes", NodeHealthBudget.roundTimeoutMs(nodes) > slowestGroup(nodes))
        }
        assertEquals(8_000L, NodeHealthBudget.roundTimeoutMs(0))
        assertEquals(120_000L, NodeHealthBudget.roundTimeoutMs(10_000))
    }

    @Test fun fastGroupsKeepThreeRoundsAndSlowOnesStopAfterOne() {
        assertTrue(NodeHealthBudget.shouldRepeat(1, elapsedMs = 1_500, lastRoundMs = 1_500))
        assertTrue(NodeHealthBudget.shouldRepeat(2, elapsedMs = 3_300, lastRoundMs = 1_500))
        assertFalse(NodeHealthBudget.shouldRepeat(3, elapsedMs = 5_000, lastRoundMs = 1_500))
        assertFalse(NodeHealthBudget.shouldRepeat(1, elapsedMs = 40_000, lastRoundMs = 40_000))
        assertTrue(NodeHealthBudget.CLIENT_TIMEOUT_MS > NodeHealthBudget.longestTestMs)
    }
}
