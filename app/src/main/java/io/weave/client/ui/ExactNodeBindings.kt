package io.weave.client.ui

import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.subscription.ExactNodeReview

/** Only exact, directly saved references. No package names, node endpoints or fuzzy name matching. */
internal class ExactNodeBindings(
    private val epoch: String,
    private val favorites: Set<String>,
    defaultTarget: RouteTarget?,
    appTargets: Sequence<RouteTarget>,
) {
    private fun RouteTarget.fixedKey(): String? = if (kind == RouteKind.FIXED && subscriptionId != null && nodeId != null)
        "$subscriptionId/$nodeId" else null
    private val defaultKey = defaultTarget?.fixedKey()
    private val appKeys = appTargets.mapNotNull { it.fixedKey() }.toHashSet()

    data class Flags(val favorite: Boolean, val defaultExit: Boolean, val appExit: Boolean)

    /** A missing identity or restored profile means unknown, not unreferenced. */
    fun forOrigin(origin: ExactNodeReview.Origin): Flags? {
        val identity = origin.identity?.takeIf { it.epoch == epoch } ?: return null
        val key = "${origin.sourceId}/${identity.nodeId}"
        return Flags(key in favorites, key == defaultKey, key in appKeys)
    }
}
