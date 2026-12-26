package io.weave.client.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

class Android196EvidenceBenchmarkTest {
    private fun <T> compare(label: String, expected: T, prior: () -> T, current: () -> T) {
        val elapsed = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        repeat(60) { pass ->
            for (version in if (pass % 2 == 0) listOf(0, 1) else listOf(1, 0)) {
                var actual: T? = null
                val duration = measureNanoTime { actual = if (version == 0) prior() else current() }
                assertEquals(expected, actual)
                if (pass >= 20) elapsed[version].add(duration)
            }
        }
        println("BUILD196 $label prior/current median ns = ${elapsed.map { it.sorted()[20] }}")
    }

    @Test fun boundedSmallEvidenceRead() {
        val raw = "fixture-data".repeat(100).toByteArray()
        val cap = 512 * 1024
        compare("1200 B evidence / 512 KiB cap", raw.decodeToString(), {
            val buffer = ByteArray(cap + 1)
            val stream = raw.inputStream()
            var count = 0
            while (count < buffer.size) {
                val read = stream.read(buffer, count, buffer.size - count)
                if (read <= 0) break
                count += read
            }
            if (count > cap) "" else String(buffer, 0, count, Charsets.UTF_8)
        }, { readEvidenceText(raw.inputStream(), cap, raw.size.toLong()) })
    }

    @Test fun distinctAppOwnersByObservedHost() {
        val rows = List(500) { i ->
            RecordedRequest(i.toLong(), 1, 1, 1, "tcp", "host-${i % 31}.example", 443, 10000 + i % 7,
                "", "", emptyList(), 1, 1, RecordedRequest.Outcome.CLOSED, null)
        }
        fun prior() = rows.filter { it.uid > 0 }.groupBy({ it.host.lowercase() }, { it.uid }).mapValues { it.value.distinct() }
        compare("500 requests / 31 observed hosts", prior(), ::prior, { NetworkRecord(requests = rows).uidsByHost })
    }
    @Test fun mergeForegroundTrafficArchive() {
        val counts = (0 until 120).associate { i -> TrafficKey(EvidenceAxis.NODE,
            "00000000-0000-3000-8000-%012d".format(i)) to TrafficCount(i.toLong(), 2, 1) }
        val days = (1L..30L).flatMap { day -> counts.map { (key, count) -> TrafficDay(day, key, count) } }
        fun prior(): List<TrafficDay> {
            val merged = days.associate { (epoch, key, bytes) -> (epoch to key) to bytes }.toMutableMap()
            counts.filter { (k, v) -> k.valid() && v.up >= 0 && v.down >= 0 && v.appearances >= 0 }.forEach { (key, count) ->
                val index = 30L to key
                merged[index] = (merged[index] ?: TrafficCount()) + count
            }
            return merged.map { (k, v) -> TrafficDay(k.first, k.second, v) }
        }
        compare("3600 retained traffic rows / 120 counters", prior(), ::prior, { mergeTrafficDays(days, 30, counts) })
    }

}
