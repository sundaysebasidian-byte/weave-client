package io.weave.client.ui

import io.weave.client.HostAllocationCounter
import io.weave.client.core.diagnostics.CoreLogLine
import io.weave.client.core.diagnostics.CoreConnection
import java.time.Instant
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.ProxyNode
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

class Android196ProjectionBenchmarkTest {
    private fun <T> compare(label: String, prior: () -> T, current: () -> T) {
        val expected = prior()
        val elapsed = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        val allocations = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        val reportLogSamples = label == "1000 retained log rows / 20 polls"
        val reportAllocated = reportLogSamples || label == "4096 connections / owned close IDs"
        val allocationCounter = if (reportAllocated) HostAllocationCounter() else null
        repeat(60) { pass ->
            for (version in if (pass % 2 == 0) listOf(0, 1) else listOf(1, 0)) {
                var actual: T? = null
                val before = allocationCounter?.bytes()
                val duration = measureNanoTime { actual = if (version == 0) prior() else current() }
                val bytes = before?.let { allocationCounter?.bytes()?.minus(it) }
                assertEquals(expected, actual)
                if (pass >= 20) {
                    elapsed[version].add(duration)
                    if (bytes != null) allocations[version].add(bytes)
                }
            }
        }
        println("BUILD196 $label prior/current median ns = ${elapsed.map { it.sorted()[20] }}")
        if (reportAllocated) {
            val medians = allocations.map { it.sorted()[20] }
            assertEquals(true, medians.all { it >= 0 })
            println("BUILD196-CONTROL $label prior/current allocated bytes = $medians")
            if (reportLogSamples) {
                println("BUILD196-SAMPLES $label median ns prior=${elapsed[0]} current=${elapsed[1]}")
                println("BUILD196-SAMPLES $label allocated bytes prior=${allocations[0]} current=${allocations[1]}")
            }
        }
    }

    @Test fun repeatedNodeMetricSort() {
        val rows = List(4096) { i -> ProxyNode("id-$i", "node-$i", "", "s", "ss", null) }
        val health = NodeHealthIndex(rows.mapIndexedNotNull { index, node ->
            if (index % 11 == 0) null else NodeHealthSnapshot(node.name, "ss", (index * 239) % 4096)
        })
        compare("4096 node latency sort", {
            val projected = ArrayList<ProxyNode>()
            rows.forEachIndexed { index, node ->
                if (index % 128 == 0) Unit
                projected.add(node)
            }
            projected.sortWith(compareBy(nullsLast<Int>()) { health[it.name]?.latencyMs })
            projected
        }, { NodeFilter(order = NodeOrder.LATENCY).project(rows, health, true) {} })
    }

    @Test fun retainedLogSearch() {
        val rows = List(1000) { i -> VisibleLogLine(i.toLong(), CoreLogLine("info", "DNS example $i")) }
        val view = LogView("dns example 2")
        compare("1000 retained log rows / 20 polls", {
            repeat(19) { val needle = CaseFoldNeedle(view.query.trim()); rows.filter { needle.foundIn(it.message(false)) } }
            val needle = CaseFoldNeedle(view.query.trim())
            rows.filter { needle.foundIn(it.message(false)) }
        }, {
            repeat(19) { view.project(rows, false) }
            view.project(rows, false)
        })
    }
    @Test fun repeatedConnectionAppSort() {
        val rows = List(4096) { i -> CoreConnection("flow-$i", 10000 + i % 64, "", "tcp", "example.invalid",
            "Match", listOf("DIRECT"), i.toLong(), 0, "2026-01-01T00:00:00Z", true) }
        val labels = (0 until 64).associate { 10000 + it to ConnectionLabel("App-${63 - it}", Instant.EPOCH) }
        compare("4096 connections / 64 app labels", {
            val matches = filterConnectionRows(rows, "", labels, false) {}
            val projected = matches.filterIndexedTo(ArrayList()) { index, row ->
                if (index % 128 == 0) Unit
                // Mirror the prior default transport check, even for APP ordering.
                when {
                    row.network.equals("tcp", true) -> Transport.TCP
                    row.network.equals("udp", true) -> Transport.UDP
                    else -> Transport.OTHER
                }
                true
            }
            projected.sortWith(compareBy<CoreConnection>(
                { labels[it.uid]?.takeIf { name -> name.appliesTo(it) }?.text ?: "\uffff" }, { it.uid },
            ))
            projected
        }, { SocketOptions(SocketOrder.APP).project(rows, "", labels) {} })
        val installation = labels.getValue(10001)
        compare("4096 connections / owned close IDs", {
            rows.filter { it.uid == 10001 && installation.appliesTo(it) }.map { it.id }
        }, { ownedConnectionIds(rows, 10001, installation) })
    }

}
