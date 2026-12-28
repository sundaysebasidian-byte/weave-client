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
            it.uid == uid && (it.destination == "speed.cloudflare.com:443" || it.destination == "speed.cloudflare.com")
        } ?: return null
        var selected: String? = null
        for (hop in connection.chain) {
            if (!hop.startsWith("node.")) continue
            if (selected != null) return null
            selected = hop
        }
        val observed = connection.observedTerminal
        if (observed != null && io.weave.client.core.diagnostics.evidenceRoute(observed) !=
            io.weave.client.core.diagnostics.EvidenceRoute.PROXY) return null
        val fixed = selected
        if (observed == null && fixed == null) return null
        return nodes.singleOrNull {
            (fixed == null || fixedMatches(fixed, it.subscriptionId, it.id)) &&
                (observed == null || observedMatches(observed, it.subscriptionId, it.name))
        }
    }

    // Compare the same UTF-16 concatenations without allocating an alias per candidate node.
    // Long length arithmetic also keeps the offset calculations safe before indexed checks.
    private fun fixedMatches(value: String, subscription: String, id: String): Boolean =
        value.length.toLong() == 6L + subscription.length + id.length &&
            value.startsWith("node.") && value.startsWith(subscription, 5) &&
            value[5 + subscription.length] == '.' && value.startsWith(id, 6 + subscription.length)

    private fun observedMatches(value: String, subscription: String, name: String): Boolean {
        val prefixUnits = minOf(8, subscription.length)
        return value.length.toLong() == 7L + prefixUnits + name.length &&
            value.startsWith("weave:") && value.regionMatches(6, subscription, 0, prefixUnits) &&
            value[6 + prefixUnits] == ':' && value.startsWith(name, 7 + prefixUnits)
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
