package io.weave.client.ui

import io.weave.client.domain.AppRoute

internal fun affectedPreviewApps(routes: List<AppRoute>, subscriptionId: String, removedNodeIds: Set<String>): List<String> {
    if (removedNodeIds.isEmpty()) return emptyList()
    return buildList {
        for (route in routes) {
            if (route.target.subscriptionId == subscriptionId && route.target.nodeId in removedNodeIds) add(route.appName)
        }
    }
}
