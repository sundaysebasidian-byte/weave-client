package io.weave.client.subscription
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking

/** Host-side complete preparation calls, never network/display or a claim about an entire app. */
fun main(args: Array<String>) = runBlocking<Unit> {
    fun node(index: Int) = """{"name":"线路 $index – Oslo","type":"http","server":"fixture.example","port":443,"tls":true}"""
    fun grouped(start: Int, n: Int) = (start until start+n).joinToString(",") { node(it) }
    fun block(n: Int) = buildString {
        appendLine("proxies:")
        repeat(n) { index ->
            appendLine("- name: 线路 $index – Oslo")
            appendLine("  type: http")
            appendLine("  server: fixture.example")
            appendLine("  port: 443")
            appendLine("  tls: true")
        }
        appendLine("mode: direct")
    }
    val fixture = args.getOrNull(1) ?: "block"
    require(fixture in setOf("json", "block", "canonical-checkpoint"))
    val child = """{"proxies":[${grouped(4000, 108)}]}"""
    val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { SubscriptionFetchResult(child, URI(it), null) }), SubscriptionPayloadParser())
    val workloads = listOf(
        "direct" to if (fixture == "json") """{"proxies":[${grouped(0,256)}],"mode":"direct"}""" else block(256),
        "inline" to """{"proxies":[${grouped(0,32)}],"proxy-providers":{"p":{"type":"inline","payload":[${grouped(400,224)}]}}}""",
        "child" to """{"proxies":[${grouped(0,20)}],"proxy-providers":{"p":{"type":"http","url":"https://fixture.example/nodes"}}}""",
        "offline" to when (fixture) {
            "json" -> """{"proxies":[${grouped(0,96)}],"mode":"direct"}"""
            "canonical-checkpoint" -> block(96).removeSuffix("mode: direct\n")
            else -> block(96)
        },
        "uri" to (1..32).joinToString("\n") { "http://private:example@fixture.example:443#Oslo-$it" },
    )
    val expectedCounts = listOf(256,256,128,96,32)
    val bean = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    for (round in 1..args[0].toInt()) {
        for ((idx, workload) in workloads.withIndex()) {
            val (kind,input) = workload
            val bytes0 = bean.currentThreadAllocatedBytes
            val start = System.nanoTime()
            val v = if (kind == "offline") pipeline.prepareOffline(input) else pipeline.prepare(input, "https://fixture.example/root")
            val elapsed = System.nanoTime()-start
            val alloc = bean.currentThreadAllocatedBytes - bytes0
            check(v.second.nodes.size == expectedCounts[idx])
            val checksum = MessageDigest.getInstance("SHA-256").digest((v.first + "|" + v.second.toString() + "|" + v.counts + "|" + v.inputFormat).toByteArray()).joinToString("") { "%02x".format(it) }
            println("$round,$kind,$elapsed,$alloc,$checksum")
        }
    }
}
