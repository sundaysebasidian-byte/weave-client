package io.weave.client.core.quality

import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.DownloadMeasurement
import io.weave.client.core.engine.ManualScenario
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription

/** Short-lived measurements only. A DEFAULT label or the current selection cannot prove a path. */
internal object ThroughputSamples {
    private data class Key(val subscription: String, val node: String, val network: ProbeTransport)
    private val samples = LinkedHashMap<Key, List<DownloadMeasurement>>()

    fun identify(rows: List<CoreConnection>, uid: Int, nodes: List<ProxyNode>): ProxyNode? {
        val connection = rows.singleOrNull {
            it.uid == uid && it.destination in setOf("speed.cloudflare.com:443", "speed.cloudflare.com")
        } ?: return null
        val selected = connection.chain.filter { it.startsWith("node.") }
        if (selected.size > 1) return null
        val observed = connection.observedTerminal
        if (observed != null && io.weave.client.core.diagnostics.evidenceRoute(observed) !=
            io.weave.client.core.diagnostics.EvidenceRoute.PROXY) return null
        val fixed = selected.singleOrNull()
        if (observed == null && fixed == null) return null
        return nodes.singleOrNull {
            (fixed == null || fixed == "node.${it.subscriptionId}.${it.id}") &&
                (observed == null || observed == io.weave.client.core.engine.mihomoNodePrefix(it.subscriptionId) + it.name)
        }
    }

    @Synchronized fun record(node: ProxyNode, network: ProbeTransport, measurement: DownloadMeasurement) {
        if (network == ProbeTransport.ALL || measurement.bodyMegabitsPerSecond == null) return
        val key = Key(node.subscriptionId, node.id, network)
        val recent = samples.remove(key).orEmpty().filter { measurement.measuredAt - it.measuredAt in 0..ManualScenario.FRESH_MS }
        samples[key] = recent.takeLast(3) + measurement
        while (samples.size > 64) samples.remove(samples.keys.first())
    }

    data class Choice(val node: ProxyNode, val mbps: Double, val count: Int, val expires: Long)

    @Synchronized fun choose(subscription: Subscription, nodes: List<ProxyNode>, network: ProbeTransport,
        scenario: ManualScenario, now: Long): Choice? {
        if (scenario != ManualScenario.VIDEO && scenario != ManualScenario.DOWNLOAD) return null
        samples.entries.removeAll { (_, values) -> values.none { now - it.measuredAt in 0 until ManualScenario.FRESH_MS } }
        // At most 64 measured keys, but a provider may list thousands of unmeasured nodes.
        val byId = HashMap<String, List<DownloadMeasurement>>()
        for ((key, values) in samples) {
            if (key.subscription == subscription.id && key.network == network) byId[key.node] = values
        }
        if (byId.isEmpty()) return null
        var best: Choice? = null
        for (node in nodes) {
            if (node.subscriptionId != subscription.id) continue
            val measured = byId[node.id] ?: continue
            var count = 0
            var sum = 0.0
            var minimum = Double.POSITIVE_INFINITY
            var oldest = Long.MAX_VALUE
            val video = scenario == ManualScenario.VIDEO
            for (sample in measured) {
                if (now - sample.measuredAt !in 0 until ManualScenario.FRESH_MS ||
                    sample.measuredAt < (subscription.updatedAtMillis ?: 0)) continue
                oldest = minOf(oldest, sample.measuredAt)
                val rate = sample.bodyMegabitsPerSecond ?: continue
                count++
                if (video) minimum = minOf(minimum, rate) else sum += rate
            }
            if (count == 0 || (video && count < 2)) continue
            val rate = if (video) minimum else sum / count
            if (best == null || rate > best.mbps) {
                best = Choice(node, rate, count, oldest + ManualScenario.FRESH_MS)
            }
        }
        return best
    }
}
