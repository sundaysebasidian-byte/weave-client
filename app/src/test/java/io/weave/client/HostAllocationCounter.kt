package io.weave.client

/**
 * Host JVM only. Avoid a static dependency on JDK management classes in Android compilation.
 * The same small reflection overhead is included on both sides of each paired measurement.
 */
internal class HostAllocationCounter {
    private val factory = Class.forName("java.lang.management.ManagementFactory")
    private val type = Class.forName("com.sun.management.ThreadMXBean")
    private val bean = factory.getMethod("getThreadMXBean").invoke(null)
    private val tid = Thread.currentThread().id
    private val read = type.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType!!)

    init {
        check(type.isInstance(bean) && type.getMethod("isThreadAllocatedMemorySupported").invoke(bean) == true)
        if (type.getMethod("isThreadAllocatedMemoryEnabled").invoke(bean) != true) {
            type.getMethod("setThreadAllocatedMemoryEnabled", Boolean::class.javaPrimitiveType!!).invoke(bean, true)
        }
        check(bytes() >= 0)
    }

    fun bytes(): Long = read.invoke(bean, tid) as Long
}
