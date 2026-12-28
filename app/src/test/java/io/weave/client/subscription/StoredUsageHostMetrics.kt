package io.weave.client.subscription

import java.lang.management.ManagementFactory
import com.sun.management.ThreadMXBean

/** Host JVM unit-test bridge only. Android Javac's core bootclasspath excludes JDK management packages. */
object StoredUsageHostMetrics {
    private val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean

    @JvmStatic fun enable() {
        check(bean.isThreadAllocatedMemorySupported && bean.isCurrentThreadCpuTimeSupported)
        bean.isThreadAllocatedMemoryEnabled = true
        bean.isThreadCpuTimeEnabled = true
    }

    @JvmStatic fun allocatedBytes(threadId: Long): Long = bean.getThreadAllocatedBytes(threadId)
    @JvmStatic fun currentCpuTime(): Long = bean.currentThreadCpuTime
}
