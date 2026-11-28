package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class NodeChoiceFilterTest {
    private val nodes = listOf(
        ProxyNode("id", " First ", "", "a", "http", null),
        ProxyNode("id", "FIRST other", "", "b", "http", null),
        ProxyNode("id2", "Last", "", "a", "http", null),
    )

    @Test fun unfilteredPickerReusesTheCatalog() {
        assertSame(nodes, filterNodeChoices(nodes, "  "))
    }

    @Test fun queryAndReservationsKeepOrderAndScopeIdsByProvider() {
        for (term in listOf("", "  ", " fiRsT ", "unmatched")) {
            for (excluded in listOf(emptyList(), listOf(NodeRef("b", "id")), listOf(NodeRef("a", "id2")))) {
                val expected = nodes.filter {
                    NodeRef(it.subscriptionId, it.id) !in excluded &&
                        (term.isBlank() || it.name.contains(term.trim(), ignoreCase = true))
                }
                assertEquals(expected, filterNodeChoices(nodes, term, excluded))
            }
        }
    }
}
