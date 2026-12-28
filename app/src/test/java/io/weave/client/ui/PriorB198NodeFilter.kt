package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.subscription.nodeMultiplier

internal data class PriorB198NodeFilter(
    val order: NodeOrder = NodeOrder.DEFAULT,
    val probe: ProbeFilter = ProbeFilter.ALL,
    val region: String? = null,
    val protocol: String? = null,
    val multiplier: Double? = null,
) : java.io.Serializable {
    fun project(
        nodes: List<ProxyNode>, health: NodeHealthIndex, checked: Boolean, check: () -> Unit,
    ): List<ProxyNode> {
        val rows = ArrayList<ProxyNode>()
        nodes.forEachIndexed { index, node ->
            if (index % 128 == 0) check()
            if ((region == null || region == node.regionHint) &&
                (probe == ProbeFilter.ALL || probe == probeFilterFor(health[node.name], checked)) &&
                (protocol == null || protocol == node.protocol) &&
                (multiplier == null || nodeMultiplier(node.name) == multiplier)) rows.add(node)
        }
        check()
        when (order) {
            NodeOrder.DEFAULT -> Unit
            NodeOrder.NAME -> rows.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.alias ?: it.name })
            else -> {
                // At most 31 bits for a List index and 33 for signed Int score plus null.
                // Flip the sign bit before the signed primitive sort to obtain unsigned order.
                val keys = LongArray(rows.size)
                rows.forEachIndexed { index, node ->
                    if (index % 128 == 0) check()
                    val sample = health[node.name]
                    val metric = when (order) {
                        NodeOrder.LATENCY -> sample?.latencyMs
                        NodeOrder.JITTER -> sample?.jitterMs
                        NodeOrder.P95 -> sample?.p95LatencyMs
                        else -> null
                    }
                    val rank = metric?.let { it.toLong() - Int.MIN_VALUE } ?: (1L shl 32)
                    keys[index] = ((rank shl 31) or index.toLong()) xor Long.MIN_VALUE
                }
                check()
                keys.sort()
                check()
                return List(keys.size) { index ->
                    if (index % 128 == 0) check()
                    rows[(keys[index] and Int.MAX_VALUE.toLong()).toInt()]
                }
            }
        }
        return rows
    }
}
