package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareNodeNamesTest {
    @Test fun noFixedGrantDoesNotTouchTheNodeCatalog() {
        val nodes = object : AbstractList<ProxyNode>() {
            override val size = 4096
            override fun get(index: Int): ProxyNode = error("Unexpected catalog access")
        }
        assertEquals(emptyMap<NodeRef, String>(), shareNodeNames(nodes, emptyList()))
    }

    @Test fun restrictedLabelsUseExactScopeAndLastMatchLikeThePicker() {
        val rows = listOf(
            ProxyNode("id", "One", "", "p", "ss", null),
            ProxyNode("id", "Another provider", "", "q", "ss", null),
            ProxyNode("id", "Latest name", "", "p", "ss", null),
        )
        val selected = NodeRef("p", "id")
        val missing = NodeRef("wrong", "id")
        val all = mapOf(selected to "Latest name", NodeRef("q", "id") to "Another provider")
        assertEquals(all, shareNodeNames(rows, null))
        assertEquals(all.filterKeys { it == selected }, shareNodeNames(rows, listOf(missing, selected, selected)))
    }
}
