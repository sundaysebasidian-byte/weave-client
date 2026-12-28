package io.weave.client.ui

import io.weave.client.domain.AppRoute

/** Resolve only visible UIDs. Preserve the last saved route for a shared UID. */
internal fun indexConnectionTraceRoutes(
    routes: List<AppRoute>,
    visibleUids: Set<Int>,
    packagesForUid: (Int) -> Array<String>?,
): Map<Int, AppRoute> {
    if (routes.isEmpty() || visibleUids.isEmpty()) return emptyMap()
    if (routes.size == 1) {
        // A user with a single override needs only its owner. In case a package
        // appears in two results, retain the last owner as the general map does.
        val route = routes.single()
        var owner: Int? = null
        for (uid in visibleUids) {
            if (packagesForUid(uid)?.contains(route.packageName) == true) owner = uid
        }
        return owner?.let { mapOf(it to route) }.orEmpty()
    }
    val owners = if (routes.size <= 64 && routes.size <= visibleUids.size / 2) {
        // Sparse saved overrides: store only relevant packages, retaining the last
        // visible owner even when a package is reported under several UIDs.
        val relevant = HashMap<String, Int?>(routes.size + routes.size / 3 + 1)
        for (route in routes) relevant[route.packageName] = null
        for (uid in visibleUids) {
            packagesForUid(uid)?.forEach { relevant.replace(it, uid) }
        }
        relevant
    } else buildMap {
        for (uid in visibleUids) {
            packagesForUid(uid)?.forEach { put(it, uid) }
        }
    }
    return buildMap {
        for (route in routes) {
            val uid = owners[route.packageName] ?: continue
            put(uid, route)
        }
    }
}
