package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.*
import io.weave.client.core.engine.NodeHealthSnapshot
import org.junit.Assert.*
import org.junit.Test

class GroupBuilderTest {
    @Test fun relayOrderSurvivesRepairAndDuplicateHopIsRejected() {
        val refs = (1..6).map { NodeRef("provider", it.toString()) }
        val group = CustomProxyGroup(name = "relay", entry = refs[0], entryFallbacks = listOf(refs[1]),
            via = listOf(refs[2]), members = listOf(refs[3], refs[4]))
        assertEquals(group.copy(via = listOf(refs[5])), repairGroup(group, mapOf(refs[2] to refs[5])))
        assertThrows(IllegalArgumentException::class.java) { repairGroup(group, mapOf(refs[2] to refs[4])) }
    }

    @Test fun onlyUniqueResponsiveNodesPassAndJitterAffectsRank() {
        val nodes = listOf("x", "x", "y", "z", "slow", "loss", "off").mapIndexed { i, name ->
            ProxyNode(i.toString(), name, "", "sub", "", null)
        }
        val scores = NodeHealthIndex(listOf(NodeHealthSnapshot("x", "", 1), NodeHealthSnapshot("y", "", 50, jitterMs = 99),
            NodeHealthSnapshot("z", "", 60), NodeHealthSnapshot("slow", "", 900),
            NodeHealthSnapshot("loss", "", 5, packetLossPercent = 20), NodeHealthSnapshot("off", "", null)))
        assertEquals(listOf("z", "y"), rankedCandidates(nodes, scores, 300, 0).map { it.name })
    }
}
