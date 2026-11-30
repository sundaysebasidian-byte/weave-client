package io.weave.client.transfer

import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.NodeRef
import io.weave.client.routing.groupGraph

/** The caller holds the profile restore lock. Load encrypted catalogues only for actual references. */
internal fun validateRestoreReferences(
    groups: List<CustomProxyGroup>, targets: Sequence<RouteTarget>,
    loadSubscriptions: () -> Set<String>, loadNodes: () -> List<ProxyNode>, invalidGroup: () -> String,
) {
    val subscriptions by lazy(LazyThreadSafetyMode.NONE, loadSubscriptions)
    val rows by lazy(LazyThreadSafetyMode.NONE, loadNodes)
    val nodes by lazy(LazyThreadSafetyMode.NONE) { rows.mapTo(hashSetOf()) { NodeRef(it.subscriptionId, it.id) } }
    val groupIds by lazy(LazyThreadSafetyMode.NONE) { groups.mapTo(hashSetOf()) { it.id } }
    if (groups.any(CustomProxyGroup::advanced)) {
        val graph = groupGraph(groups, rows, subscriptions)
        require(groups.all { graph.resolve(it.id) != null }, invalidGroup)
    }
    for (group in groups) require(group.nodeRefs.all { it in nodes }) { "备份策略组引用的节点已不存在" }
    for (target in targets) {
        require(when (target.kind) {
            RouteKind.AUTO -> target.subscriptionId in subscriptions
            RouteKind.FIXED -> NodeRef(target.subscriptionId.orEmpty(), target.nodeId.orEmpty()) in nodes
            RouteKind.GROUP -> target.groupId in groupIds
            RouteKind.DIRECT, RouteKind.BLOCK -> true
        }) { "备份分流引用的订阅、节点或策略组已不存在" }
    }
}
