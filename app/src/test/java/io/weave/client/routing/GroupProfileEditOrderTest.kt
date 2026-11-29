package io.weave.client.routing

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupProfileEditOrderTest {
    private val first = CustomProxyGroup(name = "First", members = listOf(NodeRef("sub", "first")))
    private val second = CustomProxyGroup(name = "Second", members = listOf(NodeRef("sub", "second")))
    private val original = listOf(first, second)

    @Test fun savingTheFirstGroupDoesNotMoveIt() {
        assertEquals(original, applyGroupEdit(original, first.id, first))
        val renamed = first.copy(name = "Renamed")
        assertEquals(listOf(renamed, second), applyGroupEdit(original, first.id, renamed))
    }

    @Test fun newGroupsAppendAndDeletingKeepsTheOtherPositions() {
        val third = first.copy(id = "third", name = "Third")
        val expanded = applyGroupEdit(original, third.id, third)
        assertEquals(original + third, expanded)
        assertEquals(listOf(first, third), applyGroupEdit(expanded, second.id, null))
    }
}
