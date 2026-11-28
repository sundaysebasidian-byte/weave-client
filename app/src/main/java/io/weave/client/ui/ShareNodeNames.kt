package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef

/** A null selection is the picker; the overview only needs the refs in its displayed grants. */
internal fun shareNodeNames(nodes: List<ProxyNode>, selection: List<NodeRef>?): Map<NodeRef, String> {
    if (selection == null) return nodes.associate { NodeRef(it.subscriptionId, it.id) to it.name }
    if (selection.isEmpty()) return emptyMap()
    val bySubscription = selection.groupBy { it.subscriptionId }
    return buildMap {
        for (node in nodes) {
            // There are at most eight grants. Reuse their refs and keep the last catalog label
            // for an exact match, just as a full associate() does.
            val target = bySubscription[node.subscriptionId]?.firstOrNull { it.nodeId == node.id }
            if (target != null) put(target, node.name)
        }
    }
}
