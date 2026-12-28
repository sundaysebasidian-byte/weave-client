package io.weave.client.benchmark

import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.ui.ConnectionLabel
import io.weave.client.ui.SocketGroup
import io.weave.client.ui.SocketOrder
import io.weave.client.ui.groupSockets
import io.weave.client.ui.saturatedSum
import java.lang.management.ManagementFactory
import java.time.Instant
import kotlin.random.Random
import org.junit.Test

private fun priorGroupSockets(
    rows: List<CoreConnection>,
    labels: Map<Int, ConnectionLabel>,
    order: SocketOrder = SocketOrder.DEFAULT,
    check: () -> Unit,
): List<SocketGroup> {
    class Accumulator(val uid: Int?) {
        private val owner = uid?.let(labels::get)
        private var identified = owner?.text?.isNotBlank() == true
        private var count = 0
        private var measured = 0
        private var sent = 0L
        private var received = 0L
        private var speed: Long? = null

        fun add(row: CoreConnection) {
            count++
            if (identified && owner?.appliesTo(row) != true) identified = false
            if (!row.hasMeasuredCounters) return
            measured++
            sent = saturatedSum(sent, row.uploadBytes)
            received = saturatedSum(received, row.downloadBytes)
            row.bytesPerSecond?.let { speed = saturatedSum(speed ?: 0, it) }
        }

        fun group() = SocketGroup(uid, owner?.text?.takeIf { identified }, count, measured, sent, received, speed)
    }
    val owners = linkedMapOf<Int?, Accumulator>()
    rows.forEachIndexed { index, row ->
        if (index % 128 == 0) check()
        val id = row.uid.takeIf { it > 0 }
        owners.getOrPut(id) { Accumulator(id) }.add(row)
    }
    val groups = owners.values.map { it.group() }
    if (order == SocketOrder.APP) return groups.sortedWith(compareBy({ it.label ?: "\uffff" }, { it.uid }))
    if (order == SocketOrder.SPEED) return groups.sortedByDescending { it.speed }
    // For age, the first socket in each group already has the requested extreme timestamp.
    if (order == SocketOrder.OLDEST || order == SocketOrder.NEWEST) return groups
    return groups.sortedWith(compareByDescending<SocketGroup> { it.measured > 0 }
        .thenByDescending {
            when (order) {
                SocketOrder.UP -> it.sent
                SocketOrder.DOWN -> it.received
                else -> saturatedSum(it.sent, it.received)
            }
        }.thenByDescending { it.count })
}

private fun row(i:Int, uid:Int, up:Long, down:Long, measured:Boolean, start:String, rate:Long?) =
    CoreConnection("id-$i",uid,"","tcp","fixture.invalid","Match",emptyList(),up,down,start,measured,bytesPerSecond=rate)
private val starts=listOf("2026-12-20T00:00:00Z","2026-12-26T00:00:00.123456789Z","invalid")
private fun syntheticRows(n:Int,groups:Int):List<CoreConnection> = List(n){i->
    val owner=1000+(i*37)%groups.coerceAtLeast(1)
    row(i,if(i%41==0)-1 else owner,((i*73453L)%100003),((i*99181L)%210013),i%7!=0,starts[i%3],if(i%5==0)null else i*123L)
}
private fun labels(groups:Int)= (0 until groups).associate{j->(1000+j) to ConnectionLabel("label-${j%19}",if(j%5==0)null else Instant.EPOCH)}

class B198GroupSocketsParityTest {
    @Test fun exactOldGroupingAndOrderingAcrossAllOptionsSignedCountersAndCancellation(){
        val counts=longArrayOf(Long.MIN_VALUE,-1,0,1,2,Long.MAX_VALUE-1,Long.MAX_VALUE)
        var cases=0
        for(seed in 0 until 96){val rng=Random(seed)
            for(n in listOf(0,1,2,12,48,256,1024)){
                val rows=List(n){i->row(i,listOf(-2,0,1,2,1000,1001,1002,i)[(seed+i)%8],
                    counts[rng.nextInt(counts.size)],counts[rng.nextInt(counts.size)],rng.nextBoolean(),starts[rng.nextInt(starts.size)],
                    if(i%3==0)null else counts[rng.nextInt(counts.size)])}
                val names=(0..1002).filter{it%5==0 || it in 1..2}.associate{it to ConnectionLabel(if(it%2==0)""else "tie-${it%3}",if(it%3==0)null else Instant.EPOCH)}
                val input=if(seed%2==0)rows else java.util.LinkedList(rows)
                for(order in SocketOrder.entries){var a=0;var b=0
                    check(priorGroupSockets(input,names,order){a++}==groupSockets(input,names,order){b++})
                    check(a==b);cases++
                }
            }
        }
        val rows=syntheticRows(1024,128);val names=labels(128)
        for(order in SocketOrder.entries)for(stop in 1..8){
            fun cancelled(old:Boolean):Int {var seen=0;try{if(old)priorGroupSockets(rows,names,order){if(++seen==stop)throw java.util.concurrent.CancellationException("stop")}
                else groupSockets(rows,names,order){if(++seen==stop)throw java.util.concurrent.CancellationException("stop")};error("not cancelled")}catch(e:java.util.concurrent.CancellationException){check(e.message=="stop")};return seen}
            check(cancelled(true)==cancelled(false))
        }
        println("B198-GROUP-PARITY oldOracleCases=$cases cancellationCases=${SocketOrder.entries.size*8}")
    }
}
internal fun runGroupsProfile(fork:Int){
    val runtime=ManagementFactory.getRuntimeMXBean();val worker=System.getProperty("org.gradle.test.worker")?:error("worker")
    val klass="B198Q${(93+fork).toString().padStart(3,'0')}"
    println("B198-Q-WORKER class=$klass kind=general scope=group-sockets warmup=100 fork=$fork worker=$worker pid=${runtime.name.substringBefore('@')} start=${runtime.startTime}")
    data class Case(val label:String,val n:Int,val groups:Int,val order:SocketOrder,val repeat:Int)
    val cases=listOf(Case("group-default-4096-512",4096,512,SocketOrder.DEFAULT,1),Case("group-up-2048-512",2048,512,SocketOrder.UP,2),
        Case("group-down-512-128",512,128,SocketOrder.DOWN,8),Case("group-default-12-3",12,3,SocketOrder.DEFAULT,256),
        Case("group-total-1",1,1,SocketOrder.TOTAL,512),Case("group-total-0",0,0,SocketOrder.TOTAL,512))
    val host=B198HostPairs()
    for(c in cases){val rows=syntheticRows(c.n,c.groups);val names=labels(c.groups)
        check(priorGroupSockets(rows,names,c.order){}==groupSockets(rows,names,c.order){})
        fun work(old:Boolean):List<SocketGroup>{var result=emptyList<SocketGroup>();repeat(c.repeat){result=if(old)priorGroupSockets(rows,names,c.order){}else groupSockets(rows,names,c.order){}};return result}
        host.run(c.label,{work(true)},{work(false)})
    }
}
