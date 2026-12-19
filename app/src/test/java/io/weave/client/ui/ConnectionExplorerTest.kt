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

    @Test fun groupsRespectTheSelectedDirectionAndCombineSocketsBeforeRanking() {
        val sockets = listOf(row, row.copy(id = "b"), row.copy(id = "c", uid = 20, uploadBytes = 5, downloadBytes = 6))
        fun first(order: SocketOrder) = groupSockets(sockets, emptyMap(), order) {}.first().uid
        assertEquals(10, first(SocketOrder.DOWN))
        assertEquals(20, first(SocketOrder.UP))
    }

    @Test fun preparedResultsAreBoundToTheActiveFilterAndOwner() = kotlinx.coroutines.runBlocking {
        val sockets = List(500) { row.copy(id = it.toString()) }
        val labels = emptyMap<Int, ConnectionLabel>()
        val filter = SocketOptions(transport = Transport.TCP)
        val matches = requireNotNull(ConnectionMatches.prepare(sockets, "", labels, filter))
        assertEquals(500, matches.forDisplay(sockets, "", labels, filter)?.size)
        assertNull(matches.forDisplay(sockets, "", labels, filter.copy(uid = 20)))
        assertNull(matches.forDisplay(sockets, "", labels, filter.copy(transport = Transport.UDP)))
    }

    @Test fun missingCountersAndStartTimesAlwaysLast() {
        fun ids(order: SocketOrder) = SocketOptions(order).project(rows, "", emptyMap()) {}.map { it.id }
        assertEquals(listOf("b", "a", "?"), ids(SocketOrder.TOTAL))
        assertEquals(listOf("a", "b", "?"), ids(SocketOrder.OLDEST))
        assertEquals(listOf("b", "a", "?"), ids(SocketOrder.NEWEST))
    }
}
