package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareNodeNamesTest {
    @Test fun grantExitNeverMislabelsAPinnedExitAsAutomatic() {
        val pin = NodeRef("source", "pin")
        val groups = mapOf("g" to "Direct group")
        assertEquals("自动选择", grantExitLabel(null, null, emptyMap(), groups) { it })
        assertEquals("pin", grantExitLabel(null, pin, null, groups) { it })
        assertEquals(INVALID_EXIT_LABEL, grantExitLabel(null, pin, emptyMap(), groups) { it })
        assertEquals("Tokyo", grantExitLabel(null, pin, mapOf(pin to "🇯🇵 Tokyo"), groups) { it })
        assertEquals("Direct group", grantExitLabel("g", null, null, groups) { it })
    }

    @Test fun noFixedGrantDoesNotTouchTheNodeCatalog() {
        val nodes = object : AbstractList<ProxyNode>() {
            override val size = 4096
            override fun get(index: Int): ProxyNode = error("Unexpected catalog access")
        }
        assertEquals(emptyMap<NodeRef, String>(), routeNodeNames(nodes, emptyList()))
    }

    @Test fun sparseChainIndexReturnsAllRequestedMembersAndHopsWithoutStoringOtherRows() {
        val catalog = List(8192) { i -> ProxyNode("n-$i", "Name $i", "", "p-${i % 8}", "ss", null) }
        val requested = catalog.filterIndexed { i, _ -> i % 127 == 0 }.map { NodeRef(it.subscriptionId, it.id) }
        val all = routeNodeNames(catalog, null)
        val wanted = requested.toSet()
        assertEquals(all.filterKeys { it in wanted }, routeNodeNames(catalog, requested))
    }

    @Test fun selectedHopKeepsItsIdUntilItsOwnCurrentLabelResolves() {
        val selected = NodeRef("active", "chosen-id")
        val stale = NodeRef("other", "chosen-id")
        assertEquals("chosen-id", selected.displayNameOrId(emptyMap()))
        assertEquals("chosen-id", selected.displayNameOrId(mapOf(stale to "Stale label")))
        assertEquals("Tokyo", selected.displayNameOrId(mapOf(selected to "🇯🇵 Tokyo", stale to "Stale label")))
    }

    @Test fun groupDraftSearchDoesNotMakeHiddenLiveMembersUnlistedAndCancelledLookupsPublishNothing() {
        val rows = List(2048) { i -> ProxyNode("n-$i", "Label $i", "", "s", "ss", null) }
        val hidden = NodeRef("s", "n-1000")
        val stale = NodeRef("replaced", "n-1000")
        val hop = NodeRef("s", "n-2047")
        val members = linkedSetOf(hidden, stale)
        val labels = routeNodeNames(rows, listOf(hop) + members)
        assertEquals(mapOf(hidden to "Label 1000", hop to "Label 2047"), labels)
        assertEquals(listOf(stale), unlistedCustomGroupMembers(members, labels.keys))
        var checks = 0
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
            routeNodeNames(rows, members.toList()) {
                if (++checks == 2) throw java.util.concurrent.CancellationException()
            }
        }
        assertEquals(2, checks)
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
        assertEquals(all, routeNodeNames(rows, null))
        assertEquals(all.filterKeys { it == selected }, routeNodeNames(rows, listOf(missing, selected, selected)))
    }
}
