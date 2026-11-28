package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef

/** Share and hop pickers display provider order. The reserved hop list contains at most eight refs. */
internal fun filterNodeChoices(
    nodes: List<ProxyNode>, query: String, reserved: List<NodeRef> = emptyList(),
): List<ProxyNode> {
    val needle = query.trim()
    if (reserved.isEmpty()) {
        return if (needle.isEmpty()) nodes else nodes.filter { it.name.contains(needle, ignoreCase = true) }
    }
    return nodes.filter { node ->
        (needle.isEmpty() || node.name.contains(needle, ignoreCase = true)) &&
            reserved.none { it.subscriptionId == node.subscriptionId && it.nodeId == node.id }
    }
}
