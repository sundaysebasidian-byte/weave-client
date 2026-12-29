package io.weave.client.core.control

import org.junit.Assert.*
import org.junit.Test

class NodeAlertPolicyTest {
    // Historical policy tests explicitly simulate acknowledged delivery.
    private fun NodeAlertPolicy.decide(rows: List<NodeFailure>, now: Long) = decide(rows, now, {}, { true })
    private val now = 1_800_000_000_000L
    private fun failing(name: String, at: Long = now, failed: Long = 5, hosts: Int = 3, span: Long = 60_000) =
        NodeFailure(name, failed, hosts, at - span, at, 0)

    @Test fun oneSiteAFewFailuresOrAnOldFailureAreNotEnough() {
        listOf(failing("n", failed = 4), failing("n", hosts = 2), failing("n", span = 59_999),
            failing("n", at = now - 120_001), failing("DIRECT", hosts = 1)).forEach {
            assertNull(NodeAlertPolicy().decide(listOf(it), now).alert)
        }
        assertEquals("n", NodeAlertPolicy().decide(listOf(failing("n")), now).alert?.name)
    }

    @Test fun theHomePageTurnsOnlyForSeveralRecentFailuresOfTheNodeInUse() {
        assertEquals(ExitSignal.FINE, exitSignal(emptyList(), "n", now))
        assertEquals(ExitSignal.FINE, exitSignal(listOf(failing("other")), "n", now))
        assertEquals(ExitSignal.SILENT, exitSignal(listOf(failing("n", failed = 3, hosts = 2, span = 0)), "n", now))
        listOf(failing("n", failed = 2), failing("n", hosts = 1), failing("n", at = now - 120_001)).forEach {
            assertEquals(ExitSignal.UNANSWERED, exitSignal(listOf(it), "n", now))
        }
        assertEquals(ExitSignal.SILENT, exitSignal(listOf(failing("n"), failing("DIRECT", now - 120_001)), "n", now))
        assertEquals("the phone is offline", ExitSignal.NETWORK_DOWN, exitSignal(listOf(failing("n"), failing("DIRECT")), "n", now))
    }

    @Test fun aBrokenNetworkBlamesNoNode() {
        val rows = listOf(NodeFailure("DIRECT", 3, 2, now - 5_000, now, 0), failing("n"))
        assertNull(NodeAlertPolicy().decide(rows, now).alert)
    }

    @Test fun alertsAreSpacedAndANodeIsNotRepeated() {
        val policy = NodeAlertPolicy()
        fun at(time: Long) = policy.decide(listOf(failing("a", time), failing("b", time)), time).alert?.name
        assertEquals("a", at(now))
        assertNull(at(now + 1))
        assertEquals("b", at(now + NodeAlertPolicy.BETWEEN_MS))
        assertNull(at(now + 2 * NodeAlertPolicy.BETWEEN_MS))
        assertEquals("a", at(now + NodeAlertPolicy.PER_NODE_MS))
    }

    @Test fun recoveryIsReportedOnceAndOnlyForShownNodes() {
        val policy = NodeAlertPolicy()
        policy.decide(listOf(failing("a"), failing("b", failed = 1)), now)
        assertEquals(setOf("a"), policy.decide(emptyList(), now + 1).recovered)
        assertTrue(policy.decide(emptyList(), now + 2).recovered.isEmpty())
    }

    @Test fun aClockSetBackDoesNotSilenceAlerts() {
        val policy = NodeAlertPolicy()
        policy.decide(listOf(failing("a")), now)
        val earlier = now - 86_400_000
        assertEquals("a", policy.decide(listOf(failing("a", earlier)), earlier).alert?.name)
    }
    @Test fun futureOrPartiallyRecoveredFailuresDoNotNotify() {
        assertNull(NodeAlertPolicy().decide(listOf(failing("n", at = now + 1)), now).alert)
        assertNull(NodeAlertPolicy().decide(listOf(failing("n").copy(answeredAt = now - 1)), now).alert)
        assertNull(NodeAlertPolicy().decide(listOf(failing("n").copy(firstAt = Long.MIN_VALUE)), now).alert)
    }

    @Test fun answeredRowsRecoverAndDirectNoLongerBlamesThePhone() {
        val policy = NodeAlertPolicy()
        policy.decide(listOf(failing("n")), now)
        val recovered = failing("n").copy(answeredAt = now)
        assertEquals(ExitSignal.FINE, exitSignal(listOf(recovered), "n", now))
        assertEquals(setOf("n"), policy.decide(listOf(recovered), now + 1).recovered)
        assertTrue(policy.decide(listOf(recovered), now + 2).recovered.isEmpty())
        assertEquals(ExitSignal.SILENT, exitSignal(listOf(failing("n"), recovered.copy(name = "DIRECT")), "n", now))
        assertEquals("n", NodeAlertPolicy().decide(listOf(failing("n"), recovered.copy(name = "DIRECT")), now).alert?.name)
    }
}
