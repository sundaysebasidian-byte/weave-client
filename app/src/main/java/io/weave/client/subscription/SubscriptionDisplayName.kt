package io.weave.client.subscription

/** A preview and the saved subscription must agree even when the cutoff lands on whitespace. */
internal fun normalizedSubscriptionName(raw: String, blankName: String): String =
    LocalSubscriptionNameLimit.truncate(raw.trim().ifEmpty { blankName }).trimEnd()
