package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.subscription.nodeMultiplier

internal data class PublishedNodeFilter(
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
                val keyed = rows.mapIndexed { index, node ->
                    if (index % 128 == 0) check()
                    val sample = health[node.name]
                    node to when (order) {
                        NodeOrder.LATENCY -> sample?.latencyMs
                        NodeOrder.JITTER -> sample?.jitterMs
                        NodeOrder.P95 -> sample?.p95LatencyMs
                        else -> null
                    }
                }.sortedWith(compareBy(nullsLast<Int>()) { it.second })
                check()
                return keyed.map { it.first }
            }
        }
        return rows
    }
}
