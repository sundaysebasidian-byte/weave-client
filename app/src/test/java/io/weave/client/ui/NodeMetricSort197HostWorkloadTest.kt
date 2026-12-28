package io.weave.client.ui

import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.ProxyNode
import io.weave.client.subscription.nodeMultiplier
import java.lang.management.ManagementFactory
import com.sun.management.ThreadMXBean
import java.util.concurrent.CancellationException
import kotlin.random.Random
import org.junit.Test

/** Actual NodeFilter.project, exact prior filter/sort body, synthetic local health only. */
class NodeMetricSort197HostWorkloadTest {
    // Prior filter body copied literally from original published .28 and exact V8 source.
    private data class PriorNodeFilter(
        val order: NodeOrder = NodeOrder.DEFAULT,
        val probe: ProbeFilter = ProbeFilter.ALL,
        val region: String? = null,
        val protocol: String? = null,
        val multiplier: Double? = null,
    ) : java.io.Serializable {
        fun project(
            nodes: List<ProxyNode>, health: NodeHealthIndex, checked: Boolean, check: () -> Unit,
        ): List<ProxyNode> {
            val rows = ArrayList<ProxyNode>()
            nodes.forEachIndexed { index, node ->
                if (index % 128 == 0) check()
                if ((region == null || region == node.regionHint) &&
                    (probe == ProbeFilter.ALL || probe == probeFilterFor(health[node.name], checked)) &&
                    (protocol == null || protocol == node.protocol) &&
                    (multiplier == null || nodeMultiplier(node.name) == multiplier)) rows.add(node)
            }
            check()
            when (order) {
                NodeOrder.DEFAULT -> Unit
                NodeOrder.NAME -> rows.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.alias ?: it.name })
                else -> {
                    val keyed = rows.mapIndexed { index, node ->
                        if (index % 128 == 0) check()
                        val sample = health[node.name]
                        node to when (order) {
                            NodeOrder.LATENCY -> sample?.latencyMs
                            NodeOrder.JITTER -> sample?.jitterMs
                            NodeOrder.P95 -> sample?.p95LatencyMs
                            else -> null
                        }
                    }.sortedWith(compareBy(nullsLast<Int>()) { it.second })
                    check()
                    return keyed.map { it.first }
                }
            }
            return rows
        }
    }

    @Volatile private var sink: Any? = null
    private val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
    private fun gc() = ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionCount.coerceAtLeast(0) }
    private fun jit(): Long {
        val b = ManagementFactory.getCompilationMXBean() ?: return -1L
        return if (b.isCompilationTimeMonitoringSupported) b.totalCompilationTime else -1L
    }
    private data class Sample(val cpu: Long, val wall: Long, val alloc: Long, val gc: Long, val jit: Long)
    private fun measure(f: () -> Any?): Sample {
        val g = gc(); val j = jit(); val id = Thread.currentThread().id
        val a = bean.getThreadAllocatedBytes(id); val c = bean.currentThreadCpuTime; val w = System.nanoTime()
        sink = f()
        val cpu = bean.currentThreadCpuTime - c; val wall = System.nanoTime() - w; val alloc = bean.getThreadAllocatedBytes(id) - a
        val g2 = gc(); val j2 = jit()
        return Sample(cpu, wall, alloc, g2 - g, if (j < 0 || j2 < j) -1 else j2 - j)
    }
    private fun nodes(n: Int) = List(n) { i ->
        ProxyNode("id$i", "Tokyo $i", "", "provider" + (i % 6), "ss", null, alias = if (i % 3 == 0) "Alias $i" else null)
    }
    private fun exact(filter: NodeFilter, rows: List<ProxyNode>, health: NodeHealthIndex, checked: Boolean) {
        val old = PriorNodeFilter(filter.order, filter.probe, filter.region, filter.protocol, filter.multiplier)
            .project(rows, health, checked) {}
        val newer = filter.project(rows, health, checked) {}
        check(old == newer && old.indices.all { old[it] === newer[it] })
    }

    @Test fun actualNodeMetricSortParityAndMatchedWorkloads() {
        var cases = 0
        repeat(64) { seed ->
            val rng = Random(seed)
            val ns = nodes(40 + seed)
            val h = NodeHealthIndex(ns.map { i ->
                NodeHealthSnapshot(i.name, "ss",
                    listOf(null, 0, 1, Int.MIN_VALUE, Int.MAX_VALUE, rng.nextInt()).random(rng),
                    jitterMs = listOf(null, 0, 1, Int.MIN_VALUE, Int.MAX_VALUE).random(rng),
                    p95LatencyMs = listOf(null, 0, 1, Int.MIN_VALUE, Int.MAX_VALUE).random(rng))
            })
            for (order in NodeOrder.entries) for (probe in ProbeFilter.entries) {
                exact(NodeFilter(order, probe), ns, h, true)
                cases++
            }
        }
        check(cases == 1600)

        // Exact stable signed/null order plus ambiguous raw names, same provider/id/name,
        // two distinct immutable records sharing the raw name, and original filters.
        val names = listOf("max", "missing", "tie-1", "min", "tie-2", "dup", "dup", "absent")
        val rs = names.mapIndexed { i, name ->
            ProxyNode(if (i == 6) "id5" else "id$i", name, "", if (i == 6) "provider-b" else "provider-a",
                if (i % 2 == 0) "ss" else "tuic", null)
        }
        val sampleRows = listOf(
            NodeHealthSnapshot("max", "ss", Int.MAX_VALUE, jitterMs = Int.MAX_VALUE, p95LatencyMs = Int.MAX_VALUE),
            NodeHealthSnapshot("tie-1", "ss", 5, jitterMs = 5, p95LatencyMs = 5),
            NodeHealthSnapshot("min", "ss", Int.MIN_VALUE, jitterMs = Int.MIN_VALUE, p95LatencyMs = Int.MIN_VALUE),
            NodeHealthSnapshot("tie-2", "ss", 5, jitterMs = 5, p95LatencyMs = 5),
            NodeHealthSnapshot("dup", "ss", 1, jitterMs = 1, p95LatencyMs = 1),
            NodeHealthSnapshot("dup", "tuic", 2, jitterMs = 2, p95LatencyMs = 2)
        )
        val health = NodeHealthIndex(sampleRows)
        val expected = listOf(rs[3], rs[2], rs[4], rs[0], rs[1], rs[5], rs[6], rs[7])
        var boundary = 0
        val numeric = listOf(NodeOrder.LATENCY, NodeOrder.JITTER, NodeOrder.P95)
        for (order in numeric) {
            val filtered = NodeFilter(order = order).project(rs, health, true) {}
            check(filtered.indices.all { filtered[it] === expected[it] } && filtered.size == expected.size)
            boundary++
            for (checked in listOf(false, true)) for (probe in ProbeFilter.entries) {
                for (part in listOf(emptyList(), rs.take(1), rs.take(2), rs)) {
                    exact(NodeFilter(order, probe), part, health, checked)
                    boundary++
                }
                exact(NodeFilter(order, probe, protocol = "ss"), rs, health, checked)
                exact(NodeFilter(order, probe, protocol = "tuic"), rs, health, checked)
                exact(NodeFilter(order, probe, multiplier = 1.5), rs, health, checked)
                boundary += 3
            }
        }
        val rated = listOf(
            ProxyNode("ra", "Tokyo 1.5x", "JP", "a", "ss", null),
            ProxyNode("rb", "Boston 1.5x", "US", "a", "ss", null),
            ProxyNode("rc", "Osaka 2x", "JP", "a", "ss", null),
            ProxyNode("rd", "Kyoto 1.5x", "JP", "b", "tuic", null)
        )
        val ratedHealth = NodeHealthIndex(rated.mapIndexed { i, r -> NodeHealthSnapshot(r.name, r.protocol, i) })
        for (order in numeric) {
            val filter = NodeFilter(order = order, region = "JP", protocol = "ss", multiplier = 1.5)
            exact(filter, rated, ratedHealth, true)
            check(filter.project(rated, ratedHealth, true) {}.single() === rated.first())
            boundary++
        }
        check(boundary == 216)

        // 257 retained rows: 3 input polls, post-filter, 3 metric-key polls,
        // pre-sort, post-sort, and 3 output polls. Every cancellation must propagate
        // as the same exception, including during result construction.
        val cancelRows = nodes(257)
        val cancelHealth = NodeHealthIndex(cancelRows.mapIndexed { i, n ->
            NodeHealthSnapshot(n.name, "ss", i % 7, jitterMs = i % 11, p95LatencyMs = i % 13)
        })
        var cancellation = 0
        for (order in numeric) {
            var total = 0
            NodeFilter(order = order).project(cancelRows, cancelHealth, true) { total++ }
            check(total == 12)
            for (stop in 1..total) {
                var calls = 0
                val sentinel = CancellationException("synthetic-check-$stop")
                try {
                    NodeFilter(order = order).project(cancelRows, cancelHealth, true) { if (++calls == stop) throw sentinel }
                    error("cancellation was not propagated")
                } catch (e: CancellationException) {
                    check(e === sentinel && calls == stop)
                }
                cancellation++
            }
        }
        check(cancellation == 36)
        println("BUILD197-NODE-METRIC-PARITY filters=$cases boundary=$boundary cancellation=$cancellation identity=retained")

        check(bean.isThreadAllocatedMemorySupported && bean.isCurrentThreadCpuTimeSupported)
        bean.isThreadAllocatedMemoryEnabled = true
        bean.isThreadCpuTimeEnabled = true
        val fork = System.getProperty("weave.qa.fork")
        val warmup = if (fork == null) 20 else 152
        if (fork != null) {
            val worker = System.getProperty("org.gradle.test.worker") ?: error("missing worker")
            val runtime = ManagementFactory.getRuntimeMXBean(); val pid = runtime.name.substringBefore('@')
            check(fork in setOf("1", "2", "3") && worker.matches(Regex("[0-9]+")) && pid.matches(Regex("[0-9]+")))
            println("BUILD197-DIAG-PROCESS role=node-metric fork=$fork pid=$pid start=${runtime.startTime} worker=$worker warmup=$warmup")
        }
        // Exactly historical workload 48/1024/8192 plus small real catalog sentinels 1/12.
        for ((n, calls) in listOf(1 to 1200, 12 to 1200, 48 to 450, 1024 to 100, 8192 to 25)) {
            val ns = nodes(n)
            val rng = Random(12)
            val h = NodeHealthIndex(ns.mapIndexed { i, node ->
                NodeHealthSnapshot(node.name, "ss", if (i % 5 == 0) null else rng.nextInt(1000))
            })
            val old = PriorNodeFilter(order = NodeOrder.LATENCY)
            val current = NodeFilter(order = NodeOrder.LATENCY)
            exact(current, ns, h, true)
            fun a(): Any? { repeat(calls) { sink = old.project(ns, h, true) {} }; return sink }
            fun b(): Any? { repeat(calls) { sink = current.project(ns, h, true) {} }; return sink }
            repeat(warmup) { if (it % 2 == 0) { a(); b() } else { b(); a() } }
            val x = ArrayList<Sample>(40); val y = ArrayList<Sample>(40)
            repeat(40) { if (it % 2 == 0) { x += measure(::a); y += measure(::b) } else { y += measure(::b); x += measure(::a) } }
            fun raw(rows: List<Sample>) = rows.joinToString(";") { listOf(it.cpu, it.wall, it.alloc, it.gc, it.jit).joinToString(",") }
            println("BUILD197-NODE-METRIC node-metric-$n old=${raw(x)} new=${raw(y)}")
        }
    }
}
