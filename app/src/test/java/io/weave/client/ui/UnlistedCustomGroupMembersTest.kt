package io.weave.client.ui

import io.weave.client.routing.NodeRef
import org.junit.Assert.assertEquals
import org.junit.Test

class UnlistedCustomGroupMembersTest {
    @Test fun aSavedMemberOutsideTheCatalogIsAvailableForExplicitRemoval() {
        val live = NodeRef("first", "same-id")
        val unlisted = NodeRef("second", "same-id")
        val saved = linkedSetOf(live, unlisted)
        assertEquals(listOf(unlisted), unlistedCustomGroupMembers(saved, setOf(live)))
        assertEquals(setOf(live, unlisted), saved)
        assertEquals(emptyList<NodeRef>(), unlistedCustomGroupMembers(saved, setOf(live, unlisted)))
    }

    @Test fun anEmptyCatalogDoesNotClearAnySelections() {
        val saved = linkedSetOf(NodeRef("s", "n1"), NodeRef("s", "n2"))
        assertEquals(saved.toList(), unlistedCustomGroupMembers(saved, emptySet()))
        assertEquals(2, saved.size)
    }
}
