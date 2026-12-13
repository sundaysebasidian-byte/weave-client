package io.weave.client.ui

import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.Subscription

/** The overview has no selection; a metadata-only provider cannot open a node picker. */
internal fun selectedPickerSubscription(subscriptions: List<Subscription>, id: String?): Subscription? =
    id?.let { subscriptions.firstOrNull { it.id == id && it.hasRuntimePayload } }

/** Do not imply that an unavailable, deleted, or local route belongs to another provider. */
internal fun initialExitSubscription(
    subscriptions: List<Subscription>,
    target: RouteTarget?,
): Subscription? {
    if (target == null) return subscriptions.singleOrNull { it.enabled && it.hasRuntimePayload }
    if (target.kind != RouteKind.FIXED && target.kind != RouteKind.AUTO) return null
    if (target.label == INVALID_EXIT_LABEL) return null
    return selectedPickerSubscription(subscriptions, target.subscriptionId)?.takeIf { it.enabled }
}
