package io.weave.client.ui

import io.weave.client.domain.Subscription

/** The overview has no selection; a metadata-only provider cannot open a node picker. */
internal fun selectedPickerSubscription(subscriptions: List<Subscription>, id: String?): Subscription? =
    id?.let { subscriptions.firstOrNull { it.id == id && it.hasRuntimePayload } }
