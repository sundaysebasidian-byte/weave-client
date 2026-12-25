package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionAppLabelsTest {
    @Test
    fun onlyMissingPositiveUidsResolveAwayFromTheCaller() = runBlocking {
        val caller = Thread.currentThread()
        val known = object : Set<Int> by setOf(31) {
            override fun contains(element: Int): Boolean {
                assertSame(caller, Thread.currentThread())
                return element == 31
            }
        }
        val lookedUp = mutableListOf<Int>()
        val result = resolveConnectionAppLabels(listOf(-1, 62, 31, 0, 62, 49).map { row("$it", it) }, known) { uid ->
            assertNotSame(caller, Thread.currentThread())
            lookedUp.add(uid)
            if (uid == 49) "UID 49" else "Reader"
        }
        assertSame(caller, Thread.currentThread())
        assertEquals(listOf(62, 49), lookedUp)
        assertEquals(linkedMapOf(62 to "Reader", 49 to "UID 49"), result)
    }

    @Test
    fun noMissingLabelsMeansNoLookups() = runBlocking {
        val result = resolveConnectionAppLabels<String>(listOf(0, 31, 31).map { row("$it", it) }, setOf(31)) {
            error("Unexpected label lookup for $it")
        }
        assertEquals(emptyMap<Int, String>(), result)
    }

    @Test
    fun fullPollReadsEachRowOnceAndResolvesOnlyTheOrderedDelta() = runBlocking {
        var rowReads = 0
        val repeated = listOf(0, 300, 120, 77, 120, -1)
        val uids = List(500) { index -> repeated[index % repeated.size] }
        val rows = object : AbstractList<CoreConnection>() {
            override val size = uids.size
            override fun get(index: Int): CoreConnection {
                rowReads++
                return row("$index", uids[index])
            }
        }
        val lookedUp = mutableListOf<Int>()
        val result = resolveConnectionAppLabels(rows, setOf(120)) { uid ->
            assertEquals(uids.size, rowReads)
            lookedUp.add(uid)
            "Label $uid"
        }
        assertEquals(uids.size, rowReads)
        assertEquals(listOf(300, 77), lookedUp)
        assertEquals(linkedMapOf(300 to "Label 300", 77 to "Label 77"), result)
    }

    @Test
    fun visibleUidFallbackIsSearchableWithoutResolvingAnApp() {
        val missing = row("missing", -1)
        val zero = row("zero", 0, process = " ")
        val pending = row("pending", 31)
        val rows = listOf(missing, zero, pending)
        val labels = emptyMap<Int, ConnectionLabel>()

        assertEquals("未知", connectionAppLabel(missing, null))
        assertEquals("未知", connectionAppLabel(zero, null))
        assertEquals("Unknown", connectionLeaderLabel(zero, rows, labels, "Unknown"))
        assertEquals(listOf(missing, zero), filterConnectionRows(rows, "Unknown", labels, matchUnknown = true))
        assertEquals(listOf(missing), filterConnectionRows(rows, " uid -1 ", labels))
        assertEquals(listOf(zero), filterConnectionRows(rows, "UID 0", labels))
        assertEquals(listOf(pending), filterConnectionRows(rows, "UID 31", labels))
        assertEquals(emptyList<CoreConnection>(), filterConnectionRows(rows, "UID 31", mapOf(31 to ConnectionLabel("Reader", Instant.EPOCH))))
    }

    @Test
    fun resolvedLabelsProcessAliasesDestinationsAndRulesKeepExistingMatches() {
        val resolved = row("resolved", 31, process = "reader.worker", rule = "Fixture rule")
        val processOnly = row("process", -1, process = "Fixture process")
        val destination = row("destination", 7, destination = "fixture.test")
        val rows = listOf(resolved, processOnly, destination)
        val labels = mapOf(31 to ConnectionLabel("Library Reader", Instant.EPOCH), 7 to ConnectionLabel("", Instant.EPOCH))
        assertEquals("Library Reader", connectionAppLabel(resolved, labels[31]))
        assertEquals("未知", connectionAppLabel(processOnly, null))
        assertEquals("Fixture process", connectionAppLabel(processOnly.copy(uid = 32), null))
        assertEquals("", connectionAppLabel(destination, labels[7]))
        assertSame(rows, filterConnectionRows(rows, "  ", labels))
        assertEquals(listOf(resolved), filterConnectionRows(rows, " Library Reader ", labels))
        assertEquals(listOf(resolved), filterConnectionRows(rows, "READER.WORKER", labels))
        assertEquals(rows, filterConnectionRows(rows, "FiXtUrE", labels))
        assertEquals(emptyList<CoreConnection>(), filterConnectionRows(rows, "UID -1", labels))
    }

    @Test
    fun matchingDestinationsAndRulesDoNotReadTheAppLabelCache() {
        var lookups = 0
        val labels = object : Map<Int, ConnectionLabel> by emptyMap() {
            override fun get(key: Int): ConnectionLabel? { lookups++; return null }
        }
        val rows = List(500) { i ->
            if (i % 2 == 0) row("$i", i, destination = "example.test")
            else row("$i", i, rule = "example rule")
        }
        assertEquals(rows, filterConnectionRows(rows, " EXAMPLE ", labels))
        assertEquals(0, lookups)
        assertEquals(emptyList<CoreConnection>(), filterConnectionRows(rows, "no match", labels))
        assertEquals(rows.size, lookups)
    }

    @Test
    fun uidFallbackKeepsSignedDecimalAndUnicodeCaseInsensitiveMatches() {
        val rows = listOf(0, -1, Int.MIN_VALUE, Int.MAX_VALUE, 918).map { row("$it", it, process = "\u00a0") }
        val queries = listOf("UID ", "uıd", "uİ", "d -", "18", "-", ":", "1 8", "Ｕ", "https", "é") +
            (0..127).map { it.toChar().toString() }
        for (query in queries) {
            val expected = rows.filter { ("UID ${it.uid}").contains(query.trim(), ignoreCase = true) }
            assertEquals(query, expected, filterConnectionRows(rows, query, emptyMap()))
        }
    }

    @Test fun replacedLargeConnectionQueryStopsBeforeScanningTheWholeSnapshot() {
        var read = 0
        val rows = object : AbstractList<CoreConnection>() {
            override val size = 500
            override fun get(index: Int): CoreConnection { read++; return row("$index", index) }
        }
        var checks = 0
        val failure = runCatching {
            filterConnectionRows(rows, "fixture", emptyMap()) {
                if (++checks == 2) throw java.util.concurrent.CancellationException()
            }
        }.exceptionOrNull()
        assertTrue(failure is java.util.concurrent.CancellationException)
        assertEquals(129, read)
    }

    @Test fun cappedConnectionCountsNeverDescribeTheFirstPageAsTheWholePopulation() {
        assertEquals("500/700", connectionCountText(500, 200, 500))
        assertEquals("10/700", connectionCountText(500, 200, 10))
        assertEquals("…/700", connectionCountText(500, 200, null))
        assertEquals("23", connectionCountText(23, 0, 23))
        assertEquals("0/23", connectionCountText(23, 0, 0))
    }

    @Test fun ownerMustCoverEveryMeasuredSocketForATrafficBar() {
        val label = ConnectionLabel("Reader", Instant.parse("2026-01-01T00:00:00Z"))
        val current = row("live", 31).copy(hasMeasuredCounters = true, uploadBytes = 7)
        val labels = mapOf(31 to label)
        for (start in listOf("", "invalid", "2025-12-31T23:59:59.999999999Z")) {
            val old = current.copy(id = "old", startedAt = start)
            val rows = listOf(current, old)
            assertEquals("UID 31", connectionAppLabel(old, label))
            assertEquals("Reader", connectionAppLabel(current, label))
            assertEquals(listOf(current), filterConnectionRows(rows, "reader", labels))
            assertEquals(listOf(old), filterConnectionRows(rows, "UID 31", labels))
            assertEquals("UID 31", connectionLeaderLabel(current, rows, labels))
            assertEquals("Reader", connectionLeaderLabel(current, listOf(current, old.copy(uploadBytes = 0)), labels))
        }
        assertEquals("UID 31", connectionAppLabel(current, ConnectionLabel("Reader", null)))
    }

    @Test fun preparedSearchBelongsToItsSnapshotQueryAndLabelCache() = runBlocking {
        val rows = List(500) { row("row$it", it, destination = "host$it.test") }
        val labels = mapOf(1 to ConnectionLabel("Reader", Instant.EPOCH))
        val result = requireNotNull(ConnectionMatches.prepare(rows, "reader", labels))
        assertSame(rows[1], result.forDisplay(rows, "reader", labels)!!.single())
        assertEquals(null, result.forDisplay(rows.reversed(), "reader", labels))
        assertEquals(null, result.forDisplay(rows, "reader", emptyMap()))
        assertEquals(null, result.forDisplay(rows, "host1", labels))
        assertEquals(null, ConnectionMatches.prepare(rows, "", labels))
        assertEquals(null, ConnectionMatches.prepare(rows.take(128), "reader", labels))
    }

    private fun row(id: String, uid: Int, process: String = "", destination: String = "", rule: String = "") =
        CoreConnection(id, uid, process, "tcp", destination, rule, emptyList(), 0L, 0L, "2026-01-01T00:00:00Z")
}
