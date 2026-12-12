package io.weave.client.subscription

import io.weave.client.domain.SubscriptionSourceKind

internal const val LOCAL_IMPORT_SOURCE = "local://user-selected-file"
internal const val QR_IMPORT_SOURCE = "qr://locally-scanned-payload"
internal const val INLINE_IMPORT_SOURCE = "inline://pasted-payload"

/** Describe the stored source, not the screen that launched import. Never surface an unknown URI. */
internal fun subscriptionOrigin(source: String): SubscriptionSourceKind = when {
    source.startsWith("https://", ignoreCase = true) -> SubscriptionSourceKind.REMOTE
    source == LOCAL_IMPORT_SOURCE -> SubscriptionSourceKind.LOCAL_FILE
    source == QR_IMPORT_SOURCE -> SubscriptionSourceKind.QR_CODE
    source == INLINE_IMPORT_SOURCE || source == MANUAL_SOCKS_SOURCE -> SubscriptionSourceKind.INLINE
    else -> SubscriptionSourceKind.UNKNOWN
}
