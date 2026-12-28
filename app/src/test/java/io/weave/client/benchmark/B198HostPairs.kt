package io.weave.client.benchmark

import java.lang.management.ManagementFactory
import org.junit.Assert.assertEquals
internal class B198HostPairs {
    @Volatile private var sink: Any? = null
    private val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private val gc = ManagementFactory.getGarbageCollectorMXBeans()
    init {
        check(bean.isThreadAllocatedMemorySupported); bean.isThreadAllocatedMemoryEnabled = true
        check(bean.isCurrentThreadCpuTimeSupported); bean.isThreadCpuTimeEnabled = true
    }
    private fun gcCount() = gc.sumOf { it.collectionCount.coerceAtLeast(0) }
    private fun one(action: () -> Any?): LongArray {
        val id=Thread.currentThread().id;val g=gcCount()
        val a=bean.getThreadAllocatedBytes(id);val c=bean.currentThreadCpuTime;val w=System.nanoTime()
        sink=action()
        return longArrayOf(bean.currentThreadCpuTime-c,System.nanoTime()-w,bean.getThreadAllocatedBytes(id)-a,gcCount()-g)
    }
    fun run(label:String,old:()->Any?,next:()->Any?) {
        assertEquals(old(),next())
        repeat(100){if(it%2==0){one(old);one(next)}else{one(next);one(old)}}
        repeat(40){i->
            val a:LongArray; val b:LongArray
            if(i%2==0){a=one(old);b=one(next)}else{b=one(next);a=one(old)}
            println("B198-HISTORIC-RAW label=$label i=$i old=${a.joinToString(",")} new=${b.joinToString(",")}")
        }
        assertEquals(old(),next())
    }
}
