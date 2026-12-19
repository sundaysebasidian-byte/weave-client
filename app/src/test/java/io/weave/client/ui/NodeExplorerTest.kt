package io.weave.client.ui

import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.ProxyNode
import org.junit.Assert.assertEquals
import org.junit.Test

class NodeExplorerTest {
    private val rows = listOf("🇯🇵 A", "Hong Kong", "Tokyo", "B", "C").map {
        ProxyNode(it, it, "", "s", if (it == "Tokyo") "ss" else "tuic", null)
    }
    private val samples = listOf(
        NodeHealthSnapshot("🇯🇵 A", "tuic", 100, jitterMs = 5),
        NodeHealthSnapshot("Hong Kong", "tuic", 30, packetLossPercent = 20),
        NodeHealthSnapshot("Tokyo", "ss", null),
        NodeHealthSnapshot("B", "tuic", 2), NodeHealthSnapshot("B", "tuic", 3),
    )
    private fun names(filter: NodeFilter, checked: Boolean = true) =
        filter.project(rows, NodeHealthIndex(samples), checked) {}.map { it.name }

    @Test fun regionAndProtocolIntersect() {
        assertEquals(listOf("🇯🇵 A"), names(NodeFilter(region = "JP", protocol = "tuic")))
        assertEquals(listOf("Hong Kong"), names(NodeFilter(region = "HK")))
    }

    @Test fun distinguishesAbsentAmbiguousTimeoutAndPartial() {
        assertEquals(listOf("B", "C"), names(NodeFilter(probe = ProbeFilter.UNKNOWN)))
        assertEquals(listOf("Tokyo"), names(NodeFilter(probe = ProbeFilter.TIMEOUT)))
        assertEquals(emptyList<String>(), names(NodeFilter(probe = ProbeFilter.TIMEOUT), checked = false))
        assertEquals(listOf("Hong Kong"), names(NodeFilter(probe = ProbeFilter.LOSS)))
    }

    @Test fun missingLastWithStableTies() {
        assertEquals(listOf("Hong Kong", "🇯🇵 A", "Tokyo", "B", "C"), names(NodeFilter(order = NodeOrder.LATENCY)))
        assertEquals("🇯🇵 A", names(NodeFilter(order = NodeOrder.JITTER)).first())
    }
}
