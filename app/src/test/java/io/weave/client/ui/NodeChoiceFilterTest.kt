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

    @Test fun protocolSearchMatchesWhatMainExitPickerShowsAndKeepsReservedHopsHidden() {
        val mixed = nodes.mapIndexed { index, row -> row.copy(protocol = if (index < 2) "WireGuard" else "SOCKS5") }
        assertEquals(listOf(mixed[1]), filterNodeChoices(mixed, " WireGUARD ", listOf(NodeRef("a", "id"))))
        assertEquals(listOf(mixed[2]), filterNodeChoices(mixed, "socks5"))
        assertEquals(mapOf("a" to listOf(mixed[0]), "b" to listOf(mixed[1])),
            groupMatchingCustomGroupNodes(mixed, "wireGUARD"))
    }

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

    @Test fun longChainReservationsExcludeOnlyExactScopedRefs() {
        val rows = List(8192) { i ->
            ProxyNode("n-${i % 800}", if (i % 4 == 0) "Archive" else "Example", "", "p-${i % 7}", "ss", null)
        }
        val excluded = listOf(NodeRef("p-0", "n-1"), NodeRef("p-1", "n-1"), NodeRef("p-6", "n-18"),
            NodeRef("p-4", "n-22"), NodeRef("p-5", "n-14"), NodeRef("p-2", "n-1"), NodeRef("p-3", "n-1"))
        for (term in listOf("", "example", "  archive  ", "none")) {
            val expected = rows.filter { NodeRef(it.subscriptionId, it.id) !in excluded && it.name.contains(term.trim(), true) }
            assertEquals(expected, filterNodeChoices(rows, term, excluded))
        }
    }

    @Test fun replacedHopSearchStopsInAtMostOneMoreChunk() {
        val growing = object : AbstractList<ProxyNode>() {
            var reads = 0
            override val size = 8192
            override fun get(index: Int): ProxyNode { reads++; return nodes[index % nodes.size] }
        }
        assertSame(growing, filterNodeChoices(growing, "") { error("Unfiltered catalog should not be projected") })
        var checks = 0
        val failure = runCatching {
            filterNodeChoices(growing, "first", listOf(NodeRef("a", "id"))) {
                if (++checks == 2) throw java.util.concurrent.CancellationException("Replaced hop query")
            }
        }.exceptionOrNull()
        assertEquals(java.util.concurrent.CancellationException::class.java, failure?.javaClass)
        assertEquals(129, growing.reads)
    }

    @Test fun manualScenarioNamesRejectTriplesAndPreserveProviderScope() {
        val rows = List(3) { nodes[0] } + nodes[1].copy(name = nodes[2].name) + nodes[2]
        assertEquals(setOf("Last"), uniqueScenarioNodeNames(rows, "a") {})
        var checks = 0
        val stopped = runCatching {
            uniqueScenarioNodeNames(List(2048) { nodes[0] }, "a") {
                if (++checks == 3) throw java.util.concurrent.CancellationException()
            }
        }.exceptionOrNull()
        assertEquals(java.util.concurrent.CancellationException::class.java, stopped?.javaClass)
    }
}
