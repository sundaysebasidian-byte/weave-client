package io.weave.client.core.diagnostics

import java.lang.management.ManagementFactory
import org.junit.Test
import kotlin.random.Random

// QA-only exact source lift: original B197 TrafficCounter class, renamed only.
// Never compiled into production. Kept separate from corrected tracked code.
internal class QaRetiredDenseTrafficCounter {
    private var previous = emptyMap<String, ObservedCounter>()
    private val routeKeys = EvidenceRoute.entries.map { TrafficKey(EvidenceAxis.ROUTE, it.name) }
    private val ruleKeys = EvidenceRule.entries.map { TrafficKey(EvidenceAxis.RULE, it.name) }
    private var timestamp: Long? = null

    private class Accumulator {
        var up = 0L
        var down = 0L
        var appearances = 0L

        fun add(forward: Long, backward: Long, added: Long) {
            up = saturated(up, forward)
            down = saturated(down, backward)
            appearances = saturated(appearances, added)
        }

        private fun saturated(a: Long, b: Long) = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
        fun count() = TrafficCount(up, down, appearances)
    }

    fun reset() {
        previous = emptyMap()
        timestamp = null
    }

    fun sample(rows: Iterable<ObservedCounter>, elapsed: Long): Map<TrafficKey, TrafficCount> {
        val before = previous
        val gap = timestamp?.let { elapsed - it }
        previous = buildMap {
            for (row in rows) if (row.id.isNotBlank() && row.lifetime.isNotBlank() && row.up >= 0 && row.down >= 0) put(row.id, row)
        }
        timestamp = elapsed
        if (gap == null || gap !in 1..6_000) return emptyMap()
        // Keep the small-frame collector unchanged. Dense aggregation has its own method.
        if (previous.size >= 512) return collectDense(before, previous)
        val result = mutableMapOf<TrafficKey, TrafficCount>()
        for (current in previous.values) {
            val old = before[current.id]
            val delta = when {
                old == null -> TrafficCount(appearances = 1)
                old.lifetime != current.lifetime || old.rule != current.rule || old.route != current.route ||
                    current.up < old.up || current.down < old.down -> continue
                current.up == old.up && current.down == old.down -> continue
                else -> TrafficCount(current.up - old.up, current.down - old.down)
            }
            val route = routeKeys[current.route.ordinal]
            val rule = ruleKeys[current.rule.ordinal]
            result[route] = result[route]?.plus(delta) ?: delta
            result[rule] = result[rule]?.plus(delta) ?: delta
            if (current.node != null && (old == null || old.node == current.node)) {
                val key = TrafficKey(EvidenceAxis.NODE, current.node)
                result[key] = result[key]?.plus(delta) ?: delta
            }
        }
        return result
    }

    private fun collectDense(before: Map<String, ObservedCounter>, currentRows: Map<String, ObservedCounter>): Map<TrafficKey, TrafficCount> {
        val result = LinkedHashMap<TrafficKey, Accumulator>()
        val routes = arrayOfNulls<Accumulator>(routeKeys.size)
        val rules = arrayOfNulls<Accumulator>(ruleKeys.size)
        val nodes = HashMap<String, Accumulator>()
        for (current in currentRows.values) {
            val old = before[current.id]
            val up: Long
            val down: Long
            val appearances: Long
            if (old == null) {
                up = 0L
                down = 0L
                appearances = 1L
            } else {
                if (old.lifetime != current.lifetime || old.rule != current.rule || old.route != current.route ||
                    current.up < old.up || current.down < old.down ||
                    current.up == old.up && current.down == old.down) continue
                up = current.up - old.up
                down = current.down - old.down
                appearances = 0L
            }
            val route = current.route.ordinal
            val rule = current.rule.ordinal
            val routeCount = routes[route] ?: Accumulator().also { routes[route] = it; result[routeKeys[route]] = it }
            val ruleCount = rules[rule] ?: Accumulator().also { rules[rule] = it; result[ruleKeys[rule]] = it }
            routeCount.add(up, down, appearances)
            ruleCount.add(up, down, appearances)
            val node = current.node
            if (node != null && (old == null || old.node == node)) {
                val nodeCount = nodes[node] ?: Accumulator().also {
                    nodes[node] = it
                    result[TrafficKey(EvidenceAxis.NODE, node)] = it
                }
                nodeCount.add(up, down, appearances)
            }
        }
        return result.mapValues { (_, value) -> value.count() }
    }
}


private data class QaSample(val wall:Long,val cpu:Long,val alloc:Long,val gc:Long,val output:Map<TrafficKey,TrafficCount>)
private val qaBean=ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
private fun qaGc():Long=ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionCount.coerceAtLeast(0) }
private fun qaMeasure(f:()->Map<TrafficKey,TrafficCount>):QaSample {
    val id=Thread.currentThread().id
    val g0=qaGc()
    val a0=qaBean.getThreadAllocatedBytes(id)
    val c0=qaBean.currentThreadCpuTime
    val w0=System.nanoTime()
    val output=f()
    val wall=System.nanoTime()-w0
    val cpu=qaBean.currentThreadCpuTime-c0
    val alloc=qaBean.getThreadAllocatedBytes(id)-a0
    return QaSample(wall,cpu,alloc,qaGc()-g0,output)
}
private fun qaEqual(a:Map<TrafficKey,TrafficCount>,b:Map<TrafficKey,TrafficCount>) {
    check(a==b && a.keys.toList()==b.keys.toList()) { "Exact ordered traffic parity" }
}
private fun qaFrame(n:Int,k:Int):List<ObservedCounter> = List(n) { i ->
    ObservedCounter("id$i","l$i",EvidenceRoute.entries[i%4],EvidenceRule.entries[i%EvidenceRule.entries.size],
        k*100L+i,k*200L+i,if(i%2==0) "node${i%64}" else null)
}
private fun qaRandomFrame(n:Int,k:Int,r:Random):List<ObservedCounter> {
    val frame=List(n) { i ->
        ObservedCounter(if(i%97==0) " " else "id${i%(n/2+1)}",if(i%111==0) "" else "life${if(i%29==0)k else i}",
            EvidenceRoute.entries[r.nextInt(4)],EvidenceRule.entries[r.nextInt(EvidenceRule.entries.size)],
            if(i%13==0) Long.MAX_VALUE else if(i%127==0) -1L else r.nextLong(0,1000),
            if(i%17==0) Long.MAX_VALUE else if(i%131==0) -1L else r.nextLong(0,1000),
            if(i%3==0) "node${i%31}" else null)
    }.shuffled(r)
    return frame+frame.take(4)
}
class Android197TrafficRollbackDiagnosticTest {
    @Test fun actualLockedKotlinPairedTraffic() {
        check(qaBean.isThreadAllocatedMemorySupported && qaBean.isCurrentThreadCpuTimeSupported)
        qaBean.isThreadAllocatedMemoryEnabled=true
        qaBean.isThreadCpuTimeEnabled=true
        val rng=Random(197)
        var count=0
        for(n in listOf(0,1,128,511,512,513,1024,4096,8192)) {
            val prior=PriorTrafficCounter(); val actual=TrafficCounter(); val retired=QaRetiredDenseTrafficCounter()
            var now=1L
            repeat(40) { k ->
                val rows=qaRandomFrame(n,k,rng)
                val a=prior.sample(rows,now); val b=actual.sample(rows,now); val c=retired.sample(rows,now)
                qaEqual(a,b);qaEqual(a,c);count++
                now+=if(k%13==0)7000L else if(k%17==0)0L else 1000L
            }
        }
        check(count==360)
        println("B197-E-V2-PARITY orderedFrames=360 variants=3")
        for(label in listOf("prior-rollback","rollback-retired")) for(n in listOf(128,512,4096)) {
            val a: (List<ObservedCounter>,Long)->Map<TrafficKey,TrafficCount>
            val b: (List<ObservedCounter>,Long)->Map<TrafficKey,TrafficCount>
            if(label=="prior-rollback"){
                val prior=PriorTrafficCounter();val rollback=TrafficCounter()
                a=prior::sample;b=rollback::sample
            } else {
                val rollback=TrafficCounter();val retired=QaRetiredDenseTrafficCounter()
                a=rollback::sample;b=retired::sample
            }
            val initial=qaFrame(n,0);qaEqual(a(initial,1),b(initial,1))
            val warm=60;val pairs=60
            for(k in 1..warm+pairs) {
                // Generate the same input outside both timed operations; no retained large corpus.
                val rows=qaFrame(n,k);val now=1+k*1000L
                val first=k%2==0
                if(k<=warm) {
                    val (old,current)=if(first) { val x=a(rows,now);val y=b(rows,now);x to y }
                        else { val y=b(rows,now);val x=a(rows,now);x to y }
                    qaEqual(old,current)
                } else {
                    val (old,current)=if(first) { val x=qaMeasure{a(rows,now)};val y=qaMeasure{b(rows,now)};x to y }
                        else { val y=qaMeasure{b(rows,now)};val x=qaMeasure{a(rows,now)};x to y }
                    qaEqual(old.output,current.output)
                    check(listOf(old,current).all { it.wall>0 && it.cpu>0 && it.alloc>=0 && it.gc>=0 })
                    println("B197-E-V2-ROW $label $n ${k-warm} ${if(first) "old" else "new"} ${old.wall},${old.cpu},${old.alloc},${old.gc} ${current.wall},${current.cpu},${current.alloc},${current.gc}")
                }
            }
        }
    }
}
