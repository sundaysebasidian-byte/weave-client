package io.weave.client.core.quality

import io.weave.client.core.engine.NodeHealthAggregator
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.ProxyNode
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProbeHistoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val day = 22_000L
    private val time = 2_000_000_000_000L
    private val sub = "local-source-id"
    private val node = ProxyNode("stable-local-node-id", "unique private label", "", sub, "socks5", null)
    private val run = NodeHealthSnapshot(node.name, node.protocol, 20)
    private fun dir() = File(temp.root, "archive")
    private fun store() = ProbeHistory(dir())

    @Test fun onlyCompletedObservedRoundsAreIncludedAndPersistedPrivately() {
        val writer = store()
        assertNull(writer.daily(day, time, sub, node.id))
        writer.record("disabled", day, day, time, sub, listOf(run), listOf(node))
        assertFalse(dir().exists())
        writer.configure(7, day)
        val cfg = writer.consent()!!
        val failure = run.copy(latencyMs = null, successfulSamples = 0)
        val other = node.copy(id = "different-node-id", name = "other private label")
        val otherRun = run.copy(name = other.name)
        val rounds = listOf(listOf(run, otherRun, otherRun), emptyList(), listOf(failure))
        writer.record(cfg.token, day, day, time, sub, NodeHealthAggregator.aggregate(rounds), listOf(node, other))
        writer.record(cfg.token, day, day, time - 10, sub, listOf(run.copy(latencyMs = 40)), listOf(node))
        writer.record(cfg.token, day, day, time + 1, sub, listOf(run), listOf(node))
        val reopened = store()
        assertEquals(listOf(ProbeHistory.Daily(day, 2, 2, 3, 30)), reopened.daily(day, time, sub, node.id))
        assertTrue(reopened.daily(day, time, sub, other.id)!!.isEmpty())
        assertTrue(reopened.daily(day, time, "other-source", node.id)!!.isEmpty())
        val data = File(dir(), "day-$day").readText()
        listOf(sub, node.id, node.name, node.protocol).forEach { assertFalse(it, data.contains(it)) }
    }

    @Test fun clearAndDisableInvalidateQueuedWritesEvenIfStorageIsReopened() {
        val writer = store()
        writer.configure(7, day)
        val first = writer.consent()!!
        writer.record(first.token, day, day, time, sub, listOf(run), listOf(node))
        writer.clear(day)
        writer.record(first.token, day, day, time, sub, listOf(run), listOf(node))
        val reopened = store()
        assertEquals(7, reopened.consent()!!.days)
        assertTrue(reopened.daily(day, time, sub, node.id)!!.isEmpty())
        val second = reopened.consent()!!
        reopened.record(second.token, day, day, time, sub, listOf(run), listOf(node))
        assertEquals(1, reopened.daily(day, time, sub, node.id)!!.single().runs)
        reopened.configure(0, day)
        reopened.record(second.token, day, day, time, sub, listOf(run), listOf(node))
        assertNull(reopened.daily(day, time, sub, node.id))
        assertTrue(dir().listFiles().orEmpty().isEmpty())
    }

    @Test fun wideningNeverResurrectsExpiredHistoryAndALateWriterCannotPruneToday() {
        val writer = store()
        writer.configure(1, day - 3)
        val first = writer.consent()!!
        writer.record(first.token, day - 3, day - 3, time - 2, sub, listOf(run), listOf(node))
        writer.configure(7, day)
        val cfg = writer.consent()!!
        writer.record(cfg.token, day, day, time, sub, listOf(run), listOf(node))
        writer.record(cfg.token, day - 1, day, time - 1, sub, listOf(run), listOf(node))
        writer.record(cfg.token, day - 7, day, time - 3, sub, listOf(run), listOf(node))
        assertEquals(listOf(day, day - 1), store().daily(day, time, sub, node.id)!!.map { it.day })
        assertFalse(File(dir(), "day-${day-3}").exists())
        writer.configure(1, day)
        assertEquals(listOf(day), store().daily(day, time, sub, node.id)!!.map { it.day })
    }

    @Test fun missingOrAmbiguousCatalogMatchIsNotAttributed() {
        val writer = store()
        writer.configure(7, day)
        val cfg = writer.consent()!!
        val collision = node.copy(id = "unrelated-id")
        writer.record(cfg.token, day, day, time, sub, listOf(run), listOf(node, collision))
        writer.record(cfg.token, day, day, time, sub, listOf(run), listOf(node.copy(subscriptionId = "other-source")))
        assertTrue(writer.daily(day, time, sub, node.id)!!.isEmpty())
        assertTrue(writer.daily(day, time, sub, collision.id)!!.isEmpty())
    }

    @Test fun shutdownFailureRevokesConsentBeforeRetryingCleanup() {
        val writer = store()
        writer.configure(7, day)
        val cfg = writer.consent()!!
        val blocked = File(dir(), "day-$day")
        assertTrue(blocked.mkdir())
        File(blocked, "block").writeText("fixture")
        assertThrows(java.io.IOException::class.java) { writer.clear(day) }
        assertNull(store().consent())
        writer.record(cfg.token, day, day, time, sub, listOf(run), listOf(node))
        assertThrows(java.io.IOException::class.java) { writer.configure(7, day) }
        assertNull(store().daily(day, time, sub, node.id))
    }

    @Test fun boundedArchiveKeepsNewestDistinctRows() {
        val writer = store()
        writer.configure(7, day)
        val cfg = writer.consent()!!
        val nodes = (0..8192).map { node.copy(id = "id-$it", name = "private-label-$it") }
        writer.record(cfg.token, day, day, time, sub,
            nodes.map { run.copy(name = it.name) } + run.copy(name = nodes.last().name), nodes)
        assertEquals(8192, File(dir(), "day-$day").useLines { it.count() })
        assertTrue(writer.daily(day, time, sub, nodes.first().id)!!.isEmpty())
        assertEquals(1, writer.daily(day, time, sub, nodes.last().id)!!.single().runs)
    }
}
