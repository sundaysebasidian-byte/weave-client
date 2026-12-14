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

    @Test fun transportFiltersIncludeOnlyMatchingRoundsAndKeepAnAggregate() {
        val writer = store()
        writer.configure(7, day)
        val token = writer.consent()!!.token
        listOf(ProbeTransport.WIFI, ProbeTransport.MOBILE, ProbeTransport.ALL).forEachIndexed { i, link ->
            writer.record(token, day, day, time - i, sub, listOf(run.copy(latencyMs = 10 + i)), listOf(node), link)
        }
        fun result(link: ProbeTransport) = store().daily(day, time, sub, node.id, link)!!.single()
        assertEquals(3, result(ProbeTransport.ALL).runs)
        assertEquals(3, File(dir(), "day-$day").readLines().size)
        assertEquals(10, result(ProbeTransport.WIFI).median)
        assertEquals(11, result(ProbeTransport.MOBILE).median)
        writer.clear(day)
        assertTrue(store().daily(day, time, sub, node.id, ProbeTransport.MOBILE)!!.isEmpty())
    }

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

    @Test fun malformedConsentCannotExposeOldHistoryOrEnableRecording() {
        val writer = store()
        writer.configure(7, day)
        val original = writer.consent()!!
        writer.record(original.token, day, day, time, sub, listOf(run), listOf(node))
        val config = File(dir(), "consent")
        val archive = File(dir(), "day-$day")
        val originalData = archive.readBytes()
        for (text in listOf(" 7", "broken 1", "${"z".repeat(36)} 7", "${original.token} 07",
            "${original.token} 9", "${original.token} 7\n", "x".repeat(128 * 1024))) {
            config.writeText(text)
            assertNull(store().consent())
            assertNull(store().daily(day, time, sub, node.id))
            store().record(text.substringBefore(' '), day, day, time + 1, sub, listOf(run), listOf(node))
            assertArrayEquals(originalData, archive.readBytes())
        }
    }

    @Test fun freshOptInDoesNotAdoptHistoryUnderCorruptConsent() {
        val writer = store()
        writer.configure(7, day)
        writer.record(writer.consent()!!.token, day, day, time, sub, listOf(run), listOf(node))
        File(dir(), "consent").writeText(" 7")
        writer.configure(7, day)
        assertEquals(emptyList<ProbeHistory.Daily>(), store().daily(day, time, sub, node.id))
    }

    @Test fun denseDailySummaryMatchesReferenceAtInclusiveCutoffs() {
        val writer = store()
        writer.configure(1, day)
        writer.record(writer.consent()!!.token, day, day, time, sub, listOf(run), listOf(node))
        val file = File(dir(), "day-$day")
        val key = file.readText().split(' ')[1]
        val foreignKey = if (key.startsWith("0")) "1" + key.drop(1) else "0" + key.drop(1)
        val rows = (1..6000).map { index ->
            val delay = (index * 73 % 10_000) + 1
            val local = index % 7 != 0
            val success = index % 3 != 0
            Triple(local, success, delay)
        }
        file.bufferedWriter().use { out ->
            for ((i, r) in rows.withIndex()) {
                val (local, success, delay) = r
                out.appendLine("${time + i} ${if (local) key else foreignKey} 2 ${if (success) 1 else 0} ${if (success) delay.toString() else "-"}")
            }
            out.appendLine("$time $key 2 5 75")
            out.appendLine("$time ${key}0 1 1 75")
        }
        for (cut in listOf(-1, 0, 1, 2, 10, 3000, 5999)) {
            val local = rows.take(cut + 1).filter { it.first }
            val delays = local.filter { it.second }.map { it.third }.sorted()
            val median = delays.takeIf { it.isNotEmpty() }?.let { (it[(it.size-1)/2] + it[it.size/2]) / 2 }
            val expected = if (local.isEmpty()) null else ProbeHistory.Daily(day, local.size, delays.size, 2 * local.size, median)
            assertEquals(expected, store().daily(day, time + cut, sub, node.id)!!.singleOrNull())
        }
    }

    @Test fun duplicateTimestampUpdatesValueWithoutInventingAnotherRun() {
        val writer = store()
        writer.configure(1, day)
        val token = writer.consent()!!.token
        writer.record(token, day, day, time, sub, listOf(run), listOf(node))
        writer.record(token, day, day, time, sub, listOf(run.copy(latencyMs = 104), run.copy(latencyMs = 300)), listOf(node))
        assertEquals(ProbeHistory.Daily(day,1,1,1,300), store().daily(day, time, sub, node.id)!!.single())
    }

    @Test fun fullBatchStopsAfterTheNewestDistinctValidRows() {
        val writer = store()
        writer.configure(1, day)
        val catalog = List(9000) { node.copy(id = "id-$it", name = "name-$it") }
        var reads = 0
        val measurements = object : AbstractList<NodeHealthSnapshot>() {
            override val size = catalog.size + 2
            override fun get(index: Int): NodeHealthSnapshot {
                reads++
                return when (index) {
                    catalog.size + 1 -> run.copy(name = catalog.last().name, latencyMs = 75)
                    catalog.size -> run.copy(name = catalog.first().name, samples = 0)
                    else -> run.copy(name = catalog[index].name)
                }
            }
        }
        writer.record(writer.consent()!!.token, day, day, time, sub, measurements, catalog)
        assertEquals(8192 + 2, reads)
        assertEquals(8192, File(dir(), "day-$day").useLines { it.count() })
        assertEquals(75, writer.daily(day, time, sub, catalog.last().id)!!.single().median)
        assertTrue(writer.daily(day, time, sub, catalog[807].id)!!.isEmpty())
        assertEquals(1, writer.daily(day, time, sub, catalog[808].id)!!.single().runs)
    }

    @Test fun archivedRowsKeepTheirExactFormatAndRejectBrokenFieldsDuringAppend() {
        val writer = store()
        writer.configure(1, day)
        val token = writer.consent()!!.token
        writer.record(token, day, day, time, sub, listOf(run), listOf(node))
        val file = File(dir(), "day-$day")
        val original = file.readText()
        val key = original.split(' ')[1]
        val broken = listOf(
            "", "$time", "1 2", "3 $key 1", "4 $key 1 1", "5 $key 1 1 7 extra",
            "6 $key  1 7", "7 $key 1 1 7 ", "8 ${key.drop(1)} 1 1 7", "9 ${key}0 1 1 7",
            "10 ${"z".repeat(32)} 1 1 7", "11 $key 1 2 7", "12 $key 1 0 7", "13 $key 1 1 -",
            "14 $key 1 1 0", "15 $key 1 1 10001", "16 $key 1 1 7 8",
        )
        file.writeText((broken + original + "17 $key 100 100 10000").joinToString("\n"))
        assertEquals(ProbeHistory.Daily(day, 2, 101, 101, 5010), writer.daily(day, time, sub, node.id)!!.single())
        writer.record(token, day, day, time + 1, sub,
            listOf(run.copy(latencyMs = null, successfulSamples = 0)), listOf(node))
        assertEquals("$original\n17 $key 100 100 10000\n${time + 1} $key 1 0 -", file.readText())
    }
}
