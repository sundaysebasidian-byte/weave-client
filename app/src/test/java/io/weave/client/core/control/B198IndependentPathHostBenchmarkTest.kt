package io.weave.client.core.control

import com.sun.management.ThreadMXBean
import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.ui.ConnectionSpeeds
import io.weave.client.ui.PriorB198ConnectionSpeeds
import java.lang.management.ManagementFactory
import java.time.LocalDate
import org.junit.Test

/**
 * Diagnostic-only source, not an ordinary release test. Run each candidate on its own
 * exact before/after tree, three fresh workers for each fixed warmup count. These test
 * actual production Kotlin methods, not Java carrier models.
 */
class B198IndependentPathHostBenchmarkTest {
    private val bean=ManagementFactory.getThreadMXBean() as ThreadMXBean
    @Volatile private var sink:Any?=null
    private data class Sample(val cpu:Long,val wall:Long,val bytes:Long,val gc:Long,val jit:Long)
    private fun gc()=ManagementFactory.getGarbageCollectorMXBeans().sumOf{it.collectionCount.coerceAtLeast(0)}
    private fun jit():Long{
        val b=ManagementFactory.getCompilationMXBean()?:return -1L
        return if(b.isCompilationTimeMonitoringSupported)b.totalCompilationTime else -1L
    }
    private fun one(action:()->Any?):Sample{
        val id=Thread.currentThread().id
        val g=gc();val j=jit()
        val a=bean.getThreadAllocatedBytes(id);val c=bean.currentThreadCpuTime;val w=System.nanoTime()
        sink=action()
        val cpu=bean.currentThreadCpuTime-c
        val wall=System.nanoTime()-w
        val alloc=bean.getThreadAllocatedBytes(id)-a
        val g2=gc();val j2=jit()
        return Sample(cpu,wall,alloc,g2-g,if(j<0||j2<j)-1L else j2-j)
    }
    private fun paired(label:String,calls:Int,warm:Int,fork:Int,a:()->Any?,b:()->Any?){
        repeat(warm){if((it+fork)%2==0){sink=a();sink=b()}else{sink=b();sink=a()}}
        val old=ArrayList<Sample>(40);val newer=ArrayList<Sample>(40)
        repeat(40){if((it+fork)%2==0){old+=one(a);newer+=one(b)}else{newer+=one(b);old+=one(a)}}
        fun raw(rows:List<Sample>)=rows.joinToString(";"){listOf(it.cpu,it.wall,it.bytes,it.gc,it.jit).joinToString(",")}
        println("B198-PATH $label calls=$calls old=${raw(old)} new=${raw(newer)}")
    }

    private fun observe(warm:Int,fork:Int){
        val day=LocalDate.of(2027,3,4)
        for((n,kind) in listOf(0 to "empty",1 to "day",12 to "month",128 to "mixed",2000 to "actual")){
            val apps=(0 until n).associate{j ->
                AppControl("app$j",offScreen=j%5==0,metered=j%7==0,background=j%11==0,
                    limitBytes=if(j%4==0 && n>1)0L else 2_000_000L+j,
                    stopAtLimit=j%3!=0,period=if(kind=="day"||(kind=="mixed"&&j%2==0))LimitPeriod.DAY else LimitPeriod.MONTH)
                    to (j%128+1000)
            }
            val counters=(1000 until 1128).associateWith{5000L+it}
            val listed=if(kind=="actual")apps.keys+List(100){AppControl("missing$it",limitBytes=1000)} else apps.keys.toList()
            val a=PriorB198AppControlLedger();val b=AppControlLedger()
            check(a.observe(apps,counters,day,listed)==b.observe(apps,counters,day,listed))
            check(a.saved()==b.saved())
            val loops=when(n){0,1,12->120;128->40;else->10}
            paired("observe-$n-$kind",loops,warm,fork,
                {repeat(loops){sink=a.observe(apps,counters,day,listed)};sink},
                {repeat(loops){sink=b.observe(apps,counters,day,listed)};sink})
            check(a.saved()==b.saved())
        }
    }

    private fun encode(warm:Int,fork:Int){
        for(n in listOf(0,1,12,128,512)){
            val rows=List(n){i->CoreAppPolicy(1000+i,i%2==0,i%3==0,-333_333L*i,2_000_000L+i)}
            check(PriorB198AppControlLedger.encode(rows,true,19427L)==AppControlLedger.encode(rows,true,19427L))
            val loops=when(n){0,1,12->256;128->64;else->16}
            paired("encode-$n",loops,warm,fork,
                {repeat(loops){sink=PriorB198AppControlLedger.encode(rows,true,19427L)};sink},
                {repeat(loops){sink=AppControlLedger.encode(rows,true,19427L)};sink})
        }
    }

    private val start="2026-12-26T00:00:00.123456789Z"
    private fun rows(n:Int,counter:Long)=List(n){i->
        CoreConnection("c$i",1000,"","tcp","x","Match",emptyList(),counter,counter,start,true)
    }
    private fun map(warm:Int,fork:Int){
        // Valid stable counters: mapping and ordinary speed-only copies. Gap: preserves
        // exact return-input identity and isolates the private previous map rebuilding.
        for((n,kind) in listOf(0 to "gap",1 to "valid",48 to "valid",4096 to "gap",4096 to "original")){
            val a=PriorB198ConnectionSpeeds();val b=ConnectionSpeeds()
            val input=rows(n,0L)
            check(a.sample(input,1L)==b.sample(input,1L))
            var ta=1L;var tb=1L;var ca=1000L;var cb=1000L
            val loops=when(n){0,1->256;48->64;else->1}
            val step=if(kind=="gap")7000L else 1000L
            fun oldAction():Any?{
                repeat(loops){
                    if(kind=="original"){
                        ca+=1000L;sink=a.sample(rows(n,ca),ca+1000L)
                    }else{ta+=step;sink=a.sample(input,ta)}
                };return sink
            }
            fun newAction():Any?{
                repeat(loops){
                    if(kind=="original"){
                        cb+=1000L;sink=b.sample(rows(n,cb),cb+1000L)
                    }else{tb+=step;sink=b.sample(input,tb)}
                };return sink
            }
            check(oldAction()==newAction())
            paired("map-$n-$kind",loops,warm,fork,::oldAction,::newAction)
            check(ta==tb&&ca==cb&&oldAction()==newAction())
        }
    }

    @Test fun freshWorkerOneIndependentCandidate(){
        val scope=System.getProperty("weave.b198.path")
        val warm=System.getProperty("weave.b198.warmup").toInt()
        val fork=System.getProperty("weave.b198.fork").toInt()
        check(scope in listOf("observe","encode","map") && warm in listOf(20,152) && fork in 1..3)
        val runtime=ManagementFactory.getRuntimeMXBean()
        val worker=System.getProperty("org.gradle.test.worker")?:error("missing actual host worker")
        check(bean.isThreadAllocatedMemorySupported&&bean.isCurrentThreadCpuTimeSupported)
        bean.isThreadAllocatedMemoryEnabled=true;bean.isThreadCpuTimeEnabled=true
        println("B198-PATH-WORKER scope=$scope warmup=$warm fork=$fork worker=$worker pid=${runtime.name.substringBefore('@')} start=${runtime.startTime}")
        when(scope){"observe"->observe(warm,fork);"encode"->encode(warm,fork);"map"->map(warm,fork);else->error("scope")}
    }
}
