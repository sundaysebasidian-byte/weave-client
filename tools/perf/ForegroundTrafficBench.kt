package io.weave.client.core.diagnostics

import java.lang.management.ManagementFactory
import com.sun.management.ThreadMXBean

/** Isolate the actual sampling entry used by the foreground connections screen; no Android / live data. */
fun main() {
    val slots = 160
    val preload = List(slots) { tick ->
        List(500) { n -> ObservedCounter("row-$n", "start", EvidenceRoute.entries[n % 3],
            EvidenceRule.entries[n % 9], n + tick * 17L, tick * 2L) }
    }
    val bean = ManagementFactory.getPlatformMXBean(ThreadMXBean::class.java)
    val id = Thread.currentThread().id
    fun cycle(idle: Boolean): Long {
        val counter = TrafficCounter()
        var sum = 0L
        for (tick in preload.indices) {
            sum += counter.sample(preload[if (idle) 0 else tick], tick * 2000L).values.sumOf { it.up }
        }
        return sum
    }
    for (idle in listOf(false, true)) {
        val expected = if (idle) 0L else (slots - 1) * 500L * 17 * 2
        repeat(15) { check(cycle(idle) == expected) }
        val nanos = ArrayList<Long>()
        val alloc = ArrayList<Long>()
        repeat(25) {
            val before = bean.getThreadAllocatedBytes(id)
            val start = System.nanoTime()
            check(cycle(idle) == expected)
            nanos += System.nanoTime() - start
            alloc += bean.getThreadAllocatedBytes(id) - before
        }
        println("500 rows, 160 polls, isIdle=$idle: medianNanos=${nanos.sorted()[12]}, allocatedBytes=${alloc.sorted()[12]}")
    }
}
