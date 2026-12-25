package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.CustomProxyGroupValidator
import io.weave.client.routing.MemberFilter

/** Local subscription metadata only. Count one past the limit, never truncate a group into eligibility. */
internal data class GroupFilterPreview(val count: Int, val examples: List<String>)

internal fun previewGroupFilter(
    nodes: List<ProxyNode>,
    filter: MemberFilter,
    checkActive: () -> Unit = {},
): GroupFilterPreview {
    var matches = 0
    val examples = ArrayList<String>(3)
    for ((index, node) in nodes.withIndex()) {
        if (index % 128 == 0) checkActive()
        if (node.hidden || node.aboveMultiplierLimit || node.subscriptionId != filter.subscriptionId || !filter.matches(node.name, node.protocol)) continue
        if (examples.size < 3) examples.add(node.alias ?: node.name)
        if (++matches > CustomProxyGroupValidator.MAX_MEMBERS) break
    }
    return GroupFilterPreview(matches, examples)
}
