package io.weave.client.ui

import io.weave.client.domain.ProxyNode

/** Certain score/favorite changes require a new sort, not another full-catalog provider filter. */
internal class PickerProviderRows(
    private val nodes: List<ProxyNode>,
    private val subscriptionId: String?,
    private val includeHidden: Boolean = false,
) {
    // Cancellation can overlap the old Default worker and its replacement. Only publish a complete
    // immutable-owned projection; either worker computes the same result if both are still active.
    @Volatile private var scoped: List<ProxyNode>? = null

    @Volatile private var byName: List<ProxyNode>? = null

    fun nameOrder(rows: List<ProxyNode>, checkActive: () -> Unit): List<ProxyNode> {
        byName?.let { return it }
        return orderRoutePickerNodes(rows, emptySet(), false, "", checkActive, null).also {
            byName = it
        }
    }

    fun get(checkActive: () -> Unit): List<ProxyNode> {
        if (subscriptionId == null) return nodes
        scoped?.let { return it }
        val rows = nodes.filterIndexed { index, node ->
            if (index % 128 == 0) checkActive()
            (includeHidden || !node.hidden) && node.subscriptionId == subscriptionId
        }
        checkActive()
        scoped = rows
        return rows
    }
}
