package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ConnectionLabelMergeTest {
    private fun row(id: Int): CoreConnection = CoreConnection("$id", id, "", "tcp", "", "", emptyList(), 0, 0, "")

    @Test fun noTimeIsSpentOnTheConnectionListWithoutNewLabelsOrAtTheCapacity() {
        val known = (0 until 511).associateWith { "Name $it" }
        val rows = object : AbstractList<CoreConnection>() {
            override val size = 500
            override fun get(index: Int): CoreConnection = error("This branch never needs active rows")
        }
        assertSame(known, mergeConnectionLabels(known, emptyMap(), rows))
        assertEquals(known + (900 to "New"), mergeConnectionLabels(known, mapOf(900 to "New"), rows))
    }

    @Test fun overCapacityKeepsExactlyTheSameActiveLabelsAndEntryOrder() {
        val known = (0 until 510).associateWith { "Known $it" }
        val rows = listOf(row(3), row(4), row(3), row(37), row(900))
        val added = linkedMapOf(900 to "New", 3 to "Renamed", 17 to "Only new")
        val expected = known.filterKeys(rows.mapTo(HashSet()) { it.uid }::contains) + added
        assertEquals(expected.entries.toList(), mergeConnectionLabels(known, added, rows).entries.toList())
    }
}
