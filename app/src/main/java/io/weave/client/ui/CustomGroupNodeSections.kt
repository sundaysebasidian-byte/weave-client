package io.weave.client.ui

import io.weave.client.domain.ProxyNode

/** Preserve first matching provider and encounter order without a temporary flat filtered list. */
internal fun groupMatchingCustomGroupNodes(
    nodes: List<ProxyNode>,
    query: String,
    checkActive: () -> Unit = {},
): Map<String, List<ProxyNode>> {
    val needle = query.trim()
    val grouped = linkedMapOf<String, MutableList<ProxyNode>>()
    var index = 0
    for (node in nodes) {
        if (index++ % 128 == 0) checkActive()
        if (needle.isEmpty() || node.name.contains(needle, ignoreCase = true)) {
            grouped.getOrPut(node.subscriptionId) { mutableListOf() }.add(node)
        }
    }
    return grouped
}
