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
    val folded = CaseFoldNeedle(needle)
    var index = 0
    for (node in nodes) {
        if (index++ % 128 == 0) checkActive()
        if (node.hidden) continue
        if (needle.isEmpty() || folded.foundIn(node.name) || node.alias?.let(folded::foundIn) == true) {
            grouped.getOrPut(node.subscriptionId) { mutableListOf() }.add(node)
        }
    }
    return grouped
}
