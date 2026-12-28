package io.weave.client.core.diagnostics

import java.lang.management.ManagementFactory
import java.math.BigInteger
import com.sun.management.ThreadMXBean
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random
import org.junit.Test

/** Actual production report constructor; literal independent prior source, no network/Android UI. */
class LatencyReport197HostWorkloadTest {
    private data class Prior(val chain: List<String>, val samples: List<LatencySample>) {
        private val times = samples.filter { it.reason == null }.map { it.rttMs.coerceAtLeast(0) }
        val succeeded: Int get() = times.size
        val failurePercent: Int get() = if (samples.isEmpty()) 100 else ((samples.size - times.size) * 100.0 / samples.size).roundToInt()
        val medianMs: Long? = times.sorted().takeIf { it.isNotEmpty() }?.let {
            val low = it[(it.size - 1) / 2]
            low + (it[it.size / 2] - low) / 2
        }
        val jitterMs: Long? = times.zipWithNext { a, b -> abs(a - b) }.let { if (it.isEmpty()) null else it.average().roundToLong() }
        val reason: FailureReason? = samples.mapNotNull { it.reason }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        companion object {
            val BEST_FIRST: Comparator<Prior> =
                compareBy<Prior> { it.medianMs == null }.thenBy { it.failurePercent }.thenBy { it.medianMs }
        }
    }

    @Volatile private var sink: Any? = null
    private val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
    private fun gc() = ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionCount.coerceAtLeast(0) }
    private fun jit(): Long {
        val b=ManagementFactory.getCompilationMXBean() ?: return -1L
        return if (b.isCompilationTimeMonitoringSupported) b.totalCompilationTime else -1L
    }
    private data class Sample(val cpu: Long,val wall: Long,val alloc: Long,val gc: Long,val jit: Long)
    private fun measure(f: () -> Any?): Sample {
        val g=gc();val j=jit();val id=Thread.currentThread().id
        val a=bean.getThreadAllocatedBytes(id);val c=bean.currentThreadCpuTime;val w=System.nanoTime()
        sink=f()
        val cpu=bean.currentThreadCpuTime-c;val wall=System.nanoTime()-w;val alloc=bean.getThreadAllocatedBytes(id)-a
        val g2=gc();val j2=jit()
        return Sample(cpu,wall,alloc,g2-g,if(j<0||j2<j)-1 else j2-j)
    }

    @Test fun actualLatencyReportParityAndNineMatchedWorkloads() {
        val chain=listOf("line")
        val rng=Random(198)
        val cases=listOf(
            emptyList(),
            listOf(LatencySample(1,-1,null)),
            listOf(LatencySample(1,Long.MAX_VALUE,null),LatencySample(1,0,null),LatencySample(1,Long.MAX_VALUE,null)),
            listOf(LatencySample(1,0,FailureReason.DNS),LatencySample(1,0,FailureReason.TIMEOUT)),
            listOf(LatencySample(1,100,null),LatencySample(1,0,FailureReason.TIMEOUT),LatencySample(1,140,null),LatencySample(1,110,null))
        ) + List(3000) { List(rng.nextInt(0,21)) {
            LatencySample(rng.nextLong(),when(rng.nextInt(12)){0->Long.MAX_VALUE;1->Long.MIN_VALUE;else->rng.nextLong(-200,5000)},
                if(rng.nextInt(3)==0) FailureReason.entries.random(rng) else null)
        } }
        fun shape(x: Prior)=listOf(x.succeeded,x.failurePercent,x.medianMs,x.jitterMs,x.reason)
        fun shape(x: LatencyReport)=listOf(x.succeeded,x.failurePercent,x.medianMs,x.jitterMs,x.reason)
        for (s in cases) {
            val a=Prior(chain,s); val b=LatencyReport(chain,s)
            check(shape(a)==shape(b) && b.chain==chain && b.samples==s)
            check(b.copy()==b && b.copy().hashCode()==b.hashCode() && shape(b.copy())==shape(b))
        }
        // The historical display statistic stays rounded; B198 deliberately ranks the
        // exact observed failure fraction instead. Keep both independent contracts.
        fun historicalOrder(a: Prior, b: Prior): Int {
            compareValues(a.medianMs == null, b.medianMs == null).let { if (it != 0) return it }
            compareValues(a.failurePercent, b.failurePercent).let { if (it != 0) return it }
            return compareValues(a.medianMs, b.medianMs)
        }
        fun exactOrder(a: Prior, b: Prior): Int {
            compareValues(a.medianMs == null, b.medianMs == null).let { if (it != 0) return it }
            val an = BigInteger.valueOf(a.samples.size.coerceAtLeast(1).toLong())
            val bn = BigInteger.valueOf(b.samples.size.coerceAtLeast(1).toLong())
            val af = an.subtract(BigInteger.valueOf(a.succeeded.toLong()))
            val bf = bn.subtract(BigInteger.valueOf(b.succeeded.toLong()))
            af.multiply(bn).compareTo(bf.multiply(an)).let { if (it != 0) return it }
            return compareValues(a.medianMs, b.medianMs)
        }
        repeat(5000) {
            val x=cases[rng.nextInt(cases.size)];val y=cases[rng.nextInt(cases.size)]
            val a=Prior(emptyList(),x);val b=Prior(emptyList(),y)
            check(Prior.BEST_FIRST.compare(a,b).compareTo(0)==historicalOrder(a,b).compareTo(0))
            check(LatencyReport.BEST_FIRST.compare(LatencyReport(emptyList(),x),LatencyReport(emptyList(),y)).compareTo(0)==
                exactOrder(a,b).compareTo(0))
        }
        // 2/7 and 5/17 both display 29%; the lower actual failure rate must win.
        val better=List(7){i->LatencySample(1,100,if(i<2)FailureReason.TIMEOUT else null)}
        val worse=List(17){i->LatencySample(1,1,if(i<5)FailureReason.TIMEOUT else null)}
        val priorBetter=Prior(chain,better);val priorWorse=Prior(chain,worse)
        check(priorBetter.failurePercent==29 && priorWorse.failurePercent==29)
        check(Prior.BEST_FIRST.compare(priorBetter,priorWorse)>0)
        check(exactOrder(priorBetter,priorWorse)<0)
        check(LatencyReport.BEST_FIRST.compare(LatencyReport(chain,better),LatencyReport(chain,worse))<0)
        println("BUILD198-LATENCY-PARITY reports=3005 ordering=5000 historicalRoundedOrdering=5000 roundedDisplay=unchanged exactComparator=fractions roundedTieReversed=true")
        check(bean.isThreadAllocatedMemorySupported && bean.isCurrentThreadCpuTimeSupported)
        bean.isThreadAllocatedMemoryEnabled=true;bean.isThreadCpuTimeEnabled=true
        val fork=System.getProperty("weave.qa.fork")
        val warmup=if(fork==null)20 else 152
        if(fork!=null) {
            val worker=System.getProperty("org.gradle.test.worker") ?: error("missing worker")
            val runtime=ManagementFactory.getRuntimeMXBean();val pid=runtime.name.substringBefore('@')
            check(fork in setOf("1","2","3") && worker.matches(Regex("[0-9]+")) && pid.matches(Regex("[0-9]+")))
            println("BUILD197-DIAG-PROCESS role=latency fork=$fork pid=$pid start=${runtime.startTime} worker=$worker warmup=$warmup")
        }
        val reasons=listOf(FailureReason.TIMEOUT,FailureReason.REFUSED,FailureReason.DNS)
        for(n in listOf(1,4,20)) for(mode in listOf("all","mixed","fail")) {
            // Same 128 prebuilt inputs, 600 constructions/batch, old and new cycle independently.
            val inputs=List(128){j->List(n){i->LatencySample(1,100L+i+j,when(mode){
                "all"->null;"fail"->reasons[(i+j)%3];else->if((i+j)%3==0)FailureReason.TIMEOUT else null
            })}}
            var oi=0;var ni=0
            fun old():Any?{repeat(600){sink=Prior(emptyList(),inputs[oi++%inputs.size])};return sink}
            fun current():Any?{repeat(600){sink=LatencyReport(emptyList(),inputs[ni++%inputs.size])};return sink}
            repeat(warmup){if(it%2==0){old();current()}else{current();old()}}
            // Measured inputs start at the original 20-warmup offset even in the deeper isolation.
            oi=20*600;ni=20*600
            val a=ArrayList<Sample>(40);val b=ArrayList<Sample>(40)
            repeat(40){if(it%2==0){a+=measure(::old);b+=measure(::current)}else{b+=measure(::current);a+=measure(::old)}}
            fun raw(x:List<Sample>)=x.joinToString(";"){listOf(it.cpu,it.wall,it.alloc,it.gc,it.jit).joinToString(",")}
            println("BUILD197-LATENCY latency-$n-$mode old=${raw(a)} new=${raw(b)}")
        }
    }
}
