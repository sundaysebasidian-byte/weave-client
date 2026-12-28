package io.weave.client.benchmark

import io.weave.client.core.diagnostics.EvidenceAxis
import io.weave.client.core.diagnostics.TrafficCount
import io.weave.client.core.diagnostics.TrafficDay
import io.weave.client.core.diagnostics.TrafficKey
import io.weave.client.core.diagnostics.DownloadMeasurement
import io.weave.client.core.engine.ManualScenario
import io.weave.client.core.quality.PriorB197ThroughputSamples
import io.weave.client.core.quality.ProbeTransport
import io.weave.client.core.quality.ThroughputSamples
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.ui.rankTraffic
import io.weave.client.ui.volume
import java.lang.management.ManagementFactory
import java.math.BigInteger
import com.sun.management.ThreadMXBean
import kotlin.random.Random
import org.junit.Test

/** Exercise actual host production methods with real domain classes, no controller or networking. */
class Android197AdditionalHostBenchmarkTest {
    private val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
    @Volatile private var sink: Any? = null

    private data class Sample(val cpu: Long, val wall: Long, val alloc: Long, val gc: Long)
    private fun gcCount(): Long = ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionCount.coerceAtLeast(0) }

    private fun measure(action: () -> Any?): Sample {
        val gc = gcCount()
        val tid = Thread.currentThread().id
        val allocation = bean.getThreadAllocatedBytes(tid)
        val cpu = bean.currentThreadCpuTime
        val time = System.nanoTime()
        sink = action()
        return Sample(bean.currentThreadCpuTime - cpu, System.nanoTime() - time,
            bean.getThreadAllocatedBytes(tid) - allocation, gcCount() - gc)
    }

    private fun paired(label: String, old: () -> Any?, current: () -> Any?) {
        check(bean.isThreadAllocatedMemorySupported && bean.isCurrentThreadCpuTimeSupported)
        bean.isThreadAllocatedMemoryEnabled = true
        bean.isThreadCpuTimeEnabled = true
        repeat(24) { if (it % 2 == 0) { sink = old(); sink = current() } else { sink = current(); sink = old() } }
        val a = ArrayList<Sample>(40)
        val b = ArrayList<Sample>(40)
        repeat(40) { if (it % 2 == 0) { a += measure(old); b += measure(current) }
            else { b += measure(current); a += measure(old) } }
        fun raw(rows: List<Sample>) = rows.joinToString(";") { listOf(it.cpu, it.wall, it.alloc, it.gc).joinToString(",") }
        println("BUILD197-PORT " + label + " old=" + raw(a) + " new=" + raw(b))
    }

    // Literal B197 pre-port expression, not a substitute algorithm.
    private fun priorRankTraffic(rows: List<TrafficDay>): List<Pair<String, TrafficCount>> =
        rows.groupingBy { it.key.name }.fold(TrafficCount()) { total, row -> total + row.count }
            .toList().sortedWith(compareByDescending<Pair<String, TrafficCount>> { it.second.volume }.thenBy { it.first })

    private fun independentNonnegativeRanking(rows: List<TrafficDay>): List<Pair<String, TrafficCount>> {
        val maximum = BigInteger.valueOf(Long.MAX_VALUE)
        val groups = LinkedHashMap<String, Array<BigInteger>>()
        for (row in rows) {
            val sums = groups.getOrPut(row.key.name) { Array(3) { BigInteger.ZERO } }
            for ((i, count) in listOf(row.count.up,row.count.down,row.count.appearances).withIndex()) {
                check(count >= 0)
                sums[i] = sums[i].add(BigInteger.valueOf(count))
            }
        }
        fun finite(value: BigInteger) = value.min(maximum).longValueExact()
        return groups.entries.sortedWith(compareByDescending<Map.Entry<String, Array<BigInteger>>> {
            finite(it.value[0].add(it.value[1]))
        }.thenBy { it.key }).map { entry ->
            entry.key to TrafficCount(finite(entry.value[0]), finite(entry.value[1]), finite(entry.value[2]))
        }
    }

    private fun independentSignedRanking(rows: List<TrafficDay>): List<Pair<String, TrafficCount>> {
        val sign = BigInteger.ONE.shiftLeft(63)
        val modulus = sign.shiftLeft(1)
        val maximum = sign.subtract(BigInteger.ONE)
        fun signed(value: BigInteger) = value.add(sign).mod(modulus).subtract(sign)
        fun add(a: BigInteger, b: Long): BigInteger {
            val operand = BigInteger.valueOf(b)
            return if (signed(maximum.subtract(a)) < operand) maximum else signed(a.add(operand))
        }
        val groups = LinkedHashMap<String, Array<BigInteger>>()
        for (row in rows) {
            val sums = groups.getOrPut(row.key.name) { Array(3) { BigInteger.ZERO } }
            sums[0] = add(sums[0], row.count.up)
            sums[1] = add(sums[1], row.count.down)
            sums[2] = add(sums[2], row.count.appearances)
        }
        return groups.map { (name, sums) ->
            name to TrafficCount(sums[0].longValueExact(), sums[1].longValueExact(), sums[2].longValueExact())
        }.sortedWith(compareByDescending<Pair<String, TrafficCount>> { it.second.volume }.thenBy { it.first })
    }

    @Test fun trafficRankPortsSaturationOrderAndMeasuredWork() {
        val rng = Random(197)
        repeat(201) {
            val rows = List(rng.nextInt(0, 201)) { i ->
                fun count() = when (rng.nextInt(4)) { 0 -> Long.MAX_VALUE; 1 -> 0L; else -> rng.nextLong(0, 1_000_000L) }
                TrafficDay(i.toLong() % 30, TrafficKey(EvidenceAxis.NODE, "n" + rng.nextInt(13)),
                    TrafficCount(count(), count(), count()))
            }
            val wanted = independentNonnegativeRanking(rows)
            check(priorRankTraffic(rows) == wanted && rankTraffic(rows) == wanted)
        }
        val extreme = TrafficDay(1, TrafficKey(EvidenceAxis.NODE,"a"), TrafficCount(Long.MAX_VALUE,1,Long.MAX_VALUE))
        val tied = TrafficDay(1, TrafficKey(EvidenceAxis.NODE,"b"), TrafficCount(Long.MAX_VALUE,1,Long.MAX_VALUE))
        check(rankTraffic(listOf(tied,extreme,extreme)) ==
            listOf("a" to TrafficCount(Long.MAX_VALUE,2,Long.MAX_VALUE),"b" to tied.count))
        // Preserve even non-domain-accepted negative test values relative to the literal prior method.
        val odd = listOf(extreme, extreme.copy(count=TrafficCount(-1,Long.MIN_VALUE,-3)), tied)
        check(priorRankTraffic(odd) == rankTraffic(odd))
        println("BUILD197-PORT-PARITY traffic=203")
        // Preserve all observed withdrawn ranking workloads and signed/wrap/saturation extremes,
        // singleton and duplicate keys, including both sides of the unchanged 420 cutoff.
        val signed = longArrayOf(Long.MIN_VALUE, Long.MIN_VALUE + 1, -2, -1, 0, 1, 2, Long.MAX_VALUE - 1, Long.MAX_VALUE)
        for (n in listOf(419, 420, 421, 3600)) {
            for ((kind, names) in listOf(1, 2, 17, 30, n / 2, n * 9 / 10, n, n - 1).withIndex()) {
                val entries = List(n) { i ->
                    val value = TrafficCount(signed[(i + kind) % signed.size],
                        signed[(i * 3 + 2 * kind) % signed.size], signed[(i * 7 + kind) % signed.size])
                    TrafficDay((i % 30).toLong(), TrafficKey(EvidenceAxis.NODE, "signed-" + (i % names)), value)
                }
                val wanted = independentSignedRanking(entries)
                check(priorRankTraffic(entries) == wanted && rankTraffic(entries) == wanted)
            }
        }
        println("BUILD197-PORT-PARITY traffic-signed=32")
        // Exact .28 rank rollback: preserve all signed values and original freshly aggregated count identity.
        check(rankTraffic(emptyList()) == priorRankTraffic(emptyList()))
        var singletonChecks = 0
        for (up in signed) for (down in signed) for (appearances in signed) {
            val count = TrafficCount(up, down, appearances)
            val row = TrafficDay(1L, TrafficKey(EvidenceAxis.NODE, "singleton"), count)
            val rows = listOf(row)
            val actual = rankTraffic(rows)
            check(TrafficCount() + count == count)
            check(actual == priorRankTraffic(rows) && actual == listOf("singleton" to count))
            check(actual.single().second !== count)
            singletonChecks++
        }
        println("BUILD197-SINGLETON-PARITY cases=$singletonChecks empty=1")

        // Keep all three original workload labels and exact original inputs/call counts.
        // Extend to actual empty/singleton, both sides of the conservative cutoff, and high uniqueness.
        data class RankWork(val label: String, val rows: Int, val names: Int, val loops: Int)
        val work = listOf(
            RankWork("traffic-rank-0", 0, 1, 1200),
            RankWork("traffic-rank-1", 1, 1, 1200),
            RankWork("traffic-rank-12", 12, 6, 1200),
            RankWork("traffic-rank-419", 419, 30, 250),
            RankWork("traffic-rank-420", 420, 30, 250),
            RankWork("traffic-rank-421", 421, 30, 250),
            RankWork("traffic-rank-3600", 3600, 30, 50),
            RankWork("traffic-rank-420-high-unique", 420, 378, 80),
            RankWork("traffic-rank-420-all-unique", 420, 420, 80),
            RankWork("traffic-rank-3600-high-unique", 3600, 3240, 15),
            RankWork("traffic-rank-3600-all-unique", 3600, 3600, 15),
        )
        for (w in work) {
            val rows = List(w.rows) { i -> TrafficDay((i % 30).toLong(), TrafficKey(EvidenceAxis.NODE,
                "node-" + (i % w.names)), TrafficCount(i.toLong(), i.toLong()*2, 1)) }
            val wanted = independentNonnegativeRanking(rows)
            check(priorRankTraffic(rows) == wanted && rankTraffic(rows) == wanted)
            paired(w.label, { repeat(w.loops) { sink = priorRankTraffic(rows) }; sink },
                { repeat(w.loops) { sink = rankTraffic(rows) }; sink })
        }
        println("BUILD197-PORT-PARITY traffic-boundary=11")
    }

    private data class ChoiceView(val node: ProxyNode, val mbps: Double, val count: Int, val expires: Long)
    private fun prior(sub: Subscription, rows: List<ProxyNode>, network: ProbeTransport, scenario: ManualScenario, now: Long) =
        PriorB197ThroughputSamples.choose(sub,rows,network,scenario,now)?.let { ChoiceView(it.node,it.mbps,it.count,it.expires) }
    private fun current(sub: Subscription, rows: List<ProxyNode>, network: ProbeTransport, scenario: ManualScenario, now: Long) =
        ThroughputSamples.choose(sub,rows,network,scenario,now)?.let { ChoiceView(it.node,it.mbps,it.count,it.expires) }
    private fun bothRecord(node: ProxyNode, network: ProbeTransport, value: DownloadMeasurement) {
        PriorB197ThroughputSamples.record(node,network,value)
        ThroughputSamples.record(node,network,value)
    }
    private fun compare(sub: Subscription, rows: List<ProxyNode>, network: ProbeTransport,
                       scenario: ManualScenario, now: Long, expected: ChoiceView?) {
        check(prior(sub,rows,network,scenario,now)==expected)
        check(current(sub,rows,network,scenario,now)==expected)
    }

    @Test fun sparseThroughputPortsPositiveTieFreshnessAndMeasuredWork() {
        val sub = Subscription("b197-port-edge", "fixture", 2, updatedAtMillis=10)
        // This process contains synthetic test records only. Prune both benchmark stores
        // at the same fixed outside-window timestamp before seeding any comparison.
        compare(sub,emptyList(),ProbeTransport.WIFI,ManualScenario.VIDEO,1_000_000_000_000L,null)
        val a = ProxyNode("a","A","",sub.id,"ss",null)
        val b = ProxyNode("b","B","",sub.id,"ss",null)
        val other = a.copy(subscriptionId="b197-port-other")
        val first=DownloadMeasurement(2_000,4_000,2_000,20)
        val second=DownloadMeasurement(1_000,4_000,2_000,21)
        bothRecord(a,ProbeTransport.WIFI,first)
        compare(sub,listOf(a,b,other),ProbeTransport.WIFI,ManualScenario.VIDEO,20,null)
        compare(sub,listOf(a,b,other),ProbeTransport.WIFI,ManualScenario.DOWNLOAD,20,
            ChoiceView(a,first.bodyMegabitsPerSecond!!,1,20+ManualScenario.FRESH_MS))
        for (node in listOf(a,b)) {
            if (node==b) bothRecord(node,ProbeTransport.WIFI,first)
            bothRecord(node,ProbeTransport.WIFI,second)
        }
        bothRecord(other,ProbeTransport.WIFI,DownloadMeasurement(Long.MAX_VALUE,1,0,21))
        val video = second.bodyMegabitsPerSecond!!
        val download = (first.bodyMegabitsPerSecond!!+video)/2
        val ordered = listOf(other,b,a,b.copy(name="Duplicate"))
        compare(sub,ordered,ProbeTransport.WIFI,ManualScenario.VIDEO,21,ChoiceView(b,video,2,20+ManualScenario.FRESH_MS))
        compare(sub,ordered,ProbeTransport.WIFI,ManualScenario.DOWNLOAD,21,ChoiceView(b,download,2,20+ManualScenario.FRESH_MS))
        compare(sub.copy(updatedAtMillis=22),ordered,ProbeTransport.WIFI,ManualScenario.VIDEO,21,null)
        compare(sub,ordered,ProbeTransport.MOBILE,ManualScenario.VIDEO,21,null)
        compare(sub,ordered,ProbeTransport.ALL,ManualScenario.VIDEO,21,null)
        compare(sub,ordered,ProbeTransport.WIFI,ManualScenario.AI,21,null)
        compare(sub,ordered,ProbeTransport.WIFI,ManualScenario.VIDEO,20+ManualScenario.FRESH_MS,null)
        compare(sub,ordered,ProbeTransport.WIFI,ManualScenario.DOWNLOAD,20+ManualScenario.FRESH_MS,
            ChoiceView(b,video,1,21+ManualScenario.FRESH_MS))
        compare(sub,ordered,ProbeTransport.WIFI,ManualScenario.DOWNLOAD,21+ManualScenario.FRESH_MS,null)
        println("BUILD197-PORT-PARITY throughput=12")
        for ((n, measured, loops) in listOf(Triple(48,4,800),Triple(48,48,800),Triple(1024,12,250),Triple(8192,16,70))) {
            val provider = Subscription("b197-port-bench-" + n + "-" + measured, "fixture", n, updatedAtMillis=10)
            compare(provider,emptyList(),ProbeTransport.WIFI,ManualScenario.VIDEO,1_000_000_000_000L,null)
            val nodes = List(n) { i -> ProxyNode("id"+i,"Node "+i,"",provider.id,"ss",null) }
            val fast = DownloadMeasurement(2_000,4_000,2_000,20)
            val slow = DownloadMeasurement(1_000,4_000,2_000,21)
            for(i in 0 until measured) {
                val node=nodes[i*n/measured]
                bothRecord(node,ProbeTransport.WIFI,fast)
                bothRecord(node,ProbeTransport.WIFI,slow)
            }
            val expected=ChoiceView(nodes[0],slow.bodyMegabitsPerSecond!!,2,20+ManualScenario.FRESH_MS)
            compare(provider,nodes,ProbeTransport.WIFI,ManualScenario.VIDEO,21,expected)
            paired("throughput-" + n + "-" + measured,
                { repeat(loops) { sink=PriorB197ThroughputSamples.choose(provider,nodes,ProbeTransport.WIFI,ManualScenario.VIDEO,21) }; sink },
                { repeat(loops) { sink=ThroughputSamples.choose(provider,nodes,ProbeTransport.WIFI,ManualScenario.VIDEO,21) }; sink })
        }
    }
}
