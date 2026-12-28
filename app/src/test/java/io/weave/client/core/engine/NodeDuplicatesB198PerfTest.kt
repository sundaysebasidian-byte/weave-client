package io.weave.client.core.engine

import java.lang.management.ManagementFactory
import org.junit.Assert.assertEquals
import org.junit.Test

private val ignoredTop = setOf("name", "state-dir")
private fun StringBuilder.originalEmit(value: Any?) {
    when (value) {
        is Map<*, *> -> {
            append('{')
            value.entries.sortedBy { it.key.toString() }.forEach { (key, child) ->
                append(key.toString()).append('=')
                originalEmit(child)
                append(',')
            }
            append('}')
        }
        is List<*> -> { append('['); value.forEach { originalEmit(it); append(',') }; append(']') }
        else -> value.toString().let { append(it.length).append(':').append(it) }
    }
}
private fun originalFingerprint(node: Map<String, Any?>): String =
    buildString { originalEmit(node - ignoredTop) }

private fun priorFind(subscriptions: List<Pair<String, List<Map<String, Any?>>>>): List<DuplicateNode> {
    val first = HashMap<String, Pair<String, String>>()
    return buildList {
        for ((id, nodes) in subscriptions) for (node in nodes) {
            if (node["dialer-proxy"] != null) continue
            val name = node["name"]?.toString() ?: continue
            val (keptId, keptName) = first.putIfAbsent(originalFingerprint(node), id to name) ?: continue
            if (keptId != id) add(DuplicateNode(keptId, keptName, id, name))
        }
    }
}

class NodeDuplicatesB198PerfTest {
    @Volatile private var sink: Any? = null
    private val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private fun current(rows: List<Pair<String,List<Map<String,Any?>>>>) = NodeDuplicates.find(rows)
    private fun fields(nodes: List<DuplicateNode>) =
        nodes.map { listOf(it.keptSubscription,it.keptName,it.subscription,it.name) }
    private val gc = ManagementFactory.getGarbageCollectorMXBeans()
    private fun gcCount() = gc.sumOf { it.collectionCount.coerceAtLeast(0) }
    private fun input(count: Int, unique: Boolean): List<Pair<String,List<Map<String,Any?>>>> {
        val providers = if (count == 1) 1 else 4
        return List(providers) { p ->
            "p$p" to List(count / providers) { i ->
                val k = if (unique) p * count + i else i
                linkedMapOf<String,Any?>("name" to "node-$p-$i", "state-dir" to "path-$p",
                    "server" to "fixture-$k.invalid", "type" to "fixture", "port" to 443,
                    "flag" to (i % 2 == 0), "nested" to linkedMapOf("name" to "inside",
                    "state-dir" to "nested", "list" to listOf(null,"a,1:b",i)))
            }
        }
    }
    private fun sample(run: () -> Any?, repeats: Int): LongArray {
        val id = Thread.currentThread().id
        val g = gcCount(); val a = bean.getThreadAllocatedBytes(id); val c = bean.currentThreadCpuTime; val w = System.nanoTime()
        repeat(repeats) { sink = run() }
        return longArrayOf(bean.currentThreadCpuTime-c,System.nanoTime()-w,bean.getThreadAllocatedBytes(id)-a,gcCount()-g)
    }
    @Test fun exactPriorAndCurrentDuplicateFinderHostPairs() {
        check(bean.isThreadAllocatedMemorySupported); bean.isThreadAllocatedMemoryEnabled=true
        check(bean.isCurrentThreadCpuTimeSupported); bean.isThreadCpuTimeEnabled=true
        for ((count,unique) in listOf(1 to false,48 to false,256 to false,8192 to false,8192 to true)) {
            val rows=input(count,unique)
            assertEquals(fields(priorFind(rows)),fields(current(rows)))
            val repeats = when(count) { 1->512; 48->48; 256->8; else->1 }
            repeat(100) { if(it%2==0){sample({priorFind(rows)},repeats);sample({current(rows)},repeats)}
                else {sample({current(rows)},repeats);sample({priorFind(rows)},repeats)} }
            repeat(40) { i ->
                val a:LongArray; val b:LongArray
                if(i%2==0){a=sample({priorFind(rows)},repeats);b=sample({current(rows)},repeats)}
                else {b=sample({current(rows)},repeats);a=sample({priorFind(rows)},repeats)}
                println("B198-DUP-RAW count=$count unique=$unique i=$i old=${a.joinToString(",")} new=${b.joinToString(",")}")
            }
            assertEquals(fields(priorFind(rows)),fields(current(rows)))
        }
    }
}
