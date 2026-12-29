package io.weave.client.ui

import io.weave.client.domain.ExitMonogram
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef

/** The region picker keeps every eligible provider-scoped member in encounter order. */
internal fun groupRegionBuckets(nodes: List<ProxyNode>): Map<String, List<NodeRef>> {
    // Build the same grouping directly, without materializing filtered nodes or region/ref pairs.
    val grouped = LinkedHashMap<String, MutableList<NodeRef>>()
    for (node in nodes) {
        if (node.hidden) continue
        val region = ExitMonogram.of(node.name) ?: continue
        grouped.getOrPut(region) { ArrayList() }.add(node.groupRef())
    }
    return grouped.toSortedMap()
}
