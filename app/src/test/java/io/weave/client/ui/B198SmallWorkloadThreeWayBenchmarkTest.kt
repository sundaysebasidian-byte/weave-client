package io.weave.client.ui

import com.sun.management.ThreadMXBean
import io.weave.client.core.diagnostics.DownloadMeasurement
import io.weave.client.core.engine.ManualScenario
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.core.quality.PriorB197ThroughputSamples
import io.weave.client.core.quality.PriorB198ThroughputSamples
import io.weave.client.core.quality.ProbeTransport
import io.weave.client.core.quality.ThroughputSamples
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import java.lang.management.ManagementFactory
import kotlin.random.Random
import org.junit.Test

/**
 * Proposed diagnostic only. Stage in an independent host-test copy, never in ordinary
 * release tests. One workload, warmup and fork per fresh Gradle test worker.
 * A = published .28, B = exact V9 .29, C = proposed .30 candidate.
 */
class B198SmallWorkloadThreeWayBenchmarkTest {
    private val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
    @Volatile private var sink: Any? = null
    private data class Sample(val cpu: Long, val wall: Long, val bytes: Long, val gc: Long, val jit: Long)
    private fun gc() = ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionCount.coerceAtLeast(0) }
    private fun jit(): Long {
        val b = ManagementFactory.getCompilationMXBean() ?: return -1
        return if (b.isCompilationTimeMonitoringSupported) b.totalCompilationTime else -1
    }
    private fun measure(action: () -> Any?): Sample {
        val id = Thread.currentThread().id
        val g = gc(); val j = jit()
        val a = bean.getThreadAllocatedBytes(id); val c = bean.currentThreadCpuTime; val w = System.nanoTime()
        sink = action()
        val cpu = bean.currentThreadCpuTime - c
        val wall = System.nanoTime() - w
        val bytes = bean.getThreadAllocatedBytes(id) - a
        val g2 = gc(); val j2 = jit()
        return Sample(cpu, wall, bytes, g2 - g, if (j < 0 || j2 < j) -1 else j2 - j)
    }
    private val orders = listOf(intArrayOf(0,1,2), intArrayOf(0,2,1), intArrayOf(1,0,2),
        intArrayOf(1,2,0), intArrayOf(2,0,1), intArrayOf(2,1,0))

    private fun node(n: Int): Triple<Int, String, List<() -> Any?>> {
        val calls = when (n) { 0,1,12 -> 1200; 48 -> 450; 1024 -> 100; 8192 -> 25; else -> error("unlisted node workload") }
        val nodes = List(n) { i ->
            ProxyNode("id$i", "Tokyo $i", "", "provider" + (i % 6), "ss", null,
                alias = if (i % 3 == 0) "Alias $i" else null)
        }
        val rng = Random(12)
        val h = NodeHealthIndex(nodes.mapIndexed { i, row ->
            NodeHealthSnapshot(row.name, "ss", if (i % 5 == 0) null else rng.nextInt(1000))
        })
        val a = PublishedNodeFilter(order = NodeOrder.LATENCY)
        val b = PriorB198NodeFilter(order = NodeOrder.LATENCY)
        val c = NodeFilter(order = NodeOrder.LATENCY)
        val pa = a.project(nodes,h,true) {}
        val pb = b.project(nodes,h,true) {}
        val pc = c.project(nodes,h,true) {}
        check(pa == pb && pb == pc && pa.indices.all { pa[it] === pb[it] && pb[it] === pc[it] })
        val actions: List<() -> Any?> = listOf(
            { repeat(calls) { sink = a.project(nodes,h,true) {} }; sink },
            { repeat(calls) { sink = b.project(nodes,h,true) {} }; sink },
            { repeat(calls) { sink = c.project(nodes,h,true) {} }; sink })
        return Triple(calls, "node-$n", actions)
    }

    private fun throughput(n: Int, measured: Int, mode: String): Triple<Int, String, List<() -> Any?>> {
        val calls = mapOf(Pair(48,4) to 800, Pair(48,48) to 800, Pair(1024,12) to 250, Pair(8192,16) to 70)
            .getValue(Pair(n,measured))
        val scenario = when (mode) { "video" -> ManualScenario.VIDEO; "download" -> ManualScenario.DOWNLOAD
            else -> error("unlisted throughput mode") }
        val sub = Subscription("b198-native-timing-$n-$measured", "fixture", n, updatedAtMillis=10L)
        val a = PriorB197ThroughputSamples
        val b = PriorB198ThroughputSamples
        val c = ThroughputSamples
        check(a.choose(sub,emptyList(),ProbeTransport.WIFI,scenario,1_000_000_000_000L) == null)
        check(b.choose(sub,emptyList(),ProbeTransport.WIFI,scenario,1_000_000_000_000L) == null)
        check(c.choose(sub,emptyList(),ProbeTransport.WIFI,scenario,1_000_000_000_000L) == null)
        val nodes = List(n) { i -> ProxyNode("id$i","Node $i","",sub.id,"ss",null) }
        val fast = DownloadMeasurement(2000,4000,2000,20)
        val slow = DownloadMeasurement(1000,4000,2000,21)
        for (i in 0 until measured) for (sample in listOf(fast,slow)) {
            val row = nodes[i*n/measured]
            a.record(row,ProbeTransport.WIFI,sample)
            b.record(row,ProbeTransport.WIFI,sample)
            c.record(row,ProbeTransport.WIFI,sample)
        }
        val pa = a.choose(sub,nodes,ProbeTransport.WIFI,scenario,21L)!!
        val pb = b.choose(sub,nodes,ProbeTransport.WIFI,scenario,21L)!!
        val pc = c.choose(sub,nodes,ProbeTransport.WIFI,scenario,21L)!!
        check(pa.node === pb.node && pb.node === pc.node && pa.mbps.toRawBits() == pb.mbps.toRawBits() &&
            pb.mbps.toRawBits() == pc.mbps.toRawBits() && pa.count == pb.count && pb.count == pc.count &&
            pa.expires == pb.expires && pb.expires == pc.expires)
        val actions: List<() -> Any?> = listOf(
            { repeat(calls) { sink = a.choose(sub,nodes,ProbeTransport.WIFI,scenario,21L) }; sink },
            { repeat(calls) { sink = b.choose(sub,nodes,ProbeTransport.WIFI,scenario,21L) }; sink },
            { repeat(calls) { sink = c.choose(sub,nodes,ProbeTransport.WIFI,scenario,21L) }; sink })
        return Triple(calls, "throughput-$n-$measured-$mode", actions)
    }

    @Test fun freshWorkerSingleExactWorkload() {
        val warm = System.getProperty("weave.b198.warmup").toInt()
        val fork = System.getProperty("weave.b198.fork").toInt()
        check(warm in listOf(20,152) && fork in 1..3)
        val spec = System.getProperty("weave.b198.workload").split('-')
        val work = when {
            spec[0] == "node" && spec.size == 2 -> node(spec[1].toInt())
            spec[0] == "throughput" && spec.size == 4 -> throughput(spec[1].toInt(),spec[2].toInt(),spec[3])
            else -> error("unlisted workload")
        }
        val worker = System.getProperty("org.gradle.test.worker") ?: error("missing actual test worker")
        val runtime = ManagementFactory.getRuntimeMXBean()
        check(bean.isThreadAllocatedMemorySupported && bean.isCurrentThreadCpuTimeSupported)
        bean.isThreadAllocatedMemoryEnabled = true; bean.isThreadCpuTimeEnabled = true
        // Each variant receives precisely the same number of warmup batches.
        repeat(warm) { k -> for (i in orders[(k + fork - 1) % orders.size]) sink = work.third[i]() }
        val samples = List(3) { ArrayList<Sample>(42) }
        repeat(42) { k -> for (i in orders[(k + fork - 1) % orders.size]) samples[i].add(measure(work.third[i])) }
        val raw = samples.map { rows ->
            rows.joinToString(";") { listOf(it.cpu,it.wall,it.bytes,it.gc,it.jit).joinToString(",") }
        }
        println("B198-STAGE label=${work.second} warmup=$warm fork=$fork worker=$worker pid=${runtime.name.substringBefore('@')} start=${runtime.startTime} calls=${work.first} sets=42")
        println("B198-RAW A=${raw[0]} B=${raw[1]} C=${raw[2]}")
    }
}
