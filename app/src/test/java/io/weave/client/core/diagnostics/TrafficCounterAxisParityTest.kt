package io.weave.client.core.diagnostics

import org.junit.Assert.*
import org.junit.Test

private class FormerTrafficCounter {
    private var previous = emptyMap<String, ObservedCounter>()
    private val routeKeys = EvidenceRoute.entries.map { TrafficKey(EvidenceAxis.ROUTE, it.name) }
    private val ruleKeys = EvidenceRule.entries.map { TrafficKey(EvidenceAxis.RULE, it.name) }
    private var timestamp: Long? = null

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
}

class TrafficCounterAxisParityTest {
    private fun row(i:Int,node:String?=null,up:Long=0,down:Long=0)=ObservedCounter("id-$i","life-$i",EvidenceRoute.entries[i%4],EvidenceRule.entries[i%9],up,down,node)

    @Test fun mixedAxisAndNodeInsertionOrderSaturationAndSnapshotsMatchFormer() {
        for(n in listOf(0,1,15,16,17,500)) {
            val old=FormerTrafficCounter();val next=TrafficCounter()
            val base=List(n){row(it,"node-${it%7}")}
            val changed=base.map{it.copy(up=Long.MAX_VALUE,down=8)}+
                row(n,"fresh",Long.MAX_VALUE,Long.MAX_VALUE)
            val frames=listOf(base,changed,changed.reversed(),changed.map{it.copy(node="changed")},base)
            val retained=mutableListOf<Pair<Map<TrafficKey,TrafficCount>,List<Pair<TrafficKey,TrafficCount>>>>()
            for((i,rows) in frames.withIndex()){
                val a=old.sample(rows.asSequence().constrainOnce().asIterable(),i*100L)
                val b=next.sample(rows.asSequence().constrainOnce().asIterable(),i*100L)
                assertEquals(a.toList(),b.toList())
                for((sample,expected) in retained)assertEquals(expected,sample.toList())
                retained += b to b.toList()
            }
            next.reset()
            for((sample,expected) in retained)assertEquals(expected,sample.toList())
        }
    }

    @Test fun sparseChangesAndDuplicateRowsAcrossBoundaryMatchFormer() {
        for(n in listOf(15,16,500)){
            val old=FormerTrafficCounter();val next=TrafficCounter()
            val rows=List(n){row(it,if(it%2==0)"node"else null,1,2)}
            assertEquals(old.sample(rows,1),next.sample(rows,1))
            val changed=rows+rows.last().copy(up=9)+row(900,up=-1)
            assertEquals(old.sample(changed,101).toList(),next.sample(changed,101).toList())
            assertEquals(old.sample(changed,102).toList(),next.sample(changed,102).toList())
            assertEquals(old.sample(changed,10000).toList(),next.sample(changed,10000).toList())
        }
    }
}
