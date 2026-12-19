package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import org.junit.Assert.*
import org.junit.Test

class ConnectionExplorerTest {
    private val row = CoreConnection("a", 10, "", "tcp", "example.org", "", listOf("DIRECT"),
        1, 4, "2026-02-01T00:00:00Z", true, "DIRECT")
    private val rows = listOf(
        row.copy(id = "?", hasMeasuredCounters = false, observedTerminal = null, startedAt = ""),
        row.copy(id = "b", network = "UDP", uploadBytes = Long.MAX_VALUE, startedAt = "2026-02-02T12:00:00Z"),
        row,
    )

    @Test fun incompleteAndMixedOwnershipCannotClaimAnAppOrZeroTraffic() {
        val names = mapOf(10 to ConnectionLabel("Reader", java.time.Instant.EPOCH))
        val groups = groupSockets(rows + rows.first().copy(uid = -1), names) {}
        assertEquals(SocketGroup(10, null, 3, 2, Long.MAX_VALUE, 8), groups.first())
        assertEquals(0, groups.last().measured)
        assertNull(groups.last().uid)
        assertEquals("Reader", groupSockets(listOf(row), names) {}.single().label)
    }

    @Test fun unknownIsNotDirectAndSearchIntersects() {
        val options = SocketOptions(transport = Transport.TCP, route = ConnectionRouteKind.DIRECT)
        assertEquals(listOf(row), options.project(rows, "Example", emptyMap()) {})
        assertTrue(options.project(rows, "absent", emptyMap()) {}.isEmpty())
    }

    @Test fun missingCountersAndStartTimesAlwaysLast() {
        fun ids(order: SocketOrder) = SocketOptions(order).project(rows, "", emptyMap()) {}.map { it.id }
        assertEquals(listOf("b", "a", "?"), ids(SocketOrder.TOTAL))
        assertEquals(listOf("a", "b", "?"), ids(SocketOrder.OLDEST))
        assertEquals(listOf("b", "a", "?"), ids(SocketOrder.NEWEST))
    }
}
