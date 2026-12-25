package io.weave.client.subscription

internal const val UNNAMED_SUBSCRIPTION = "未命名订阅"

// The legacy default is also the source key for transient, localized status messages.
internal fun String.subscriptionNameOr(default: String): String =
    if (isBlank() || this == UNNAMED_SUBSCRIPTION) default else this

// Older receivers require a non-empty name. Keep whitespace intact for input validation.
internal fun String.toTransferName(): String = ifEmpty { UNNAMED_SUBSCRIPTION }
internal fun String.fromTransferName(): String = if (this == UNNAMED_SUBSCRIPTION) "" else this

private class FoldedName<T>(val value: T, val key: String)

/** Keep the persisted ordering, including stable ties, without case-folding on every comparison. */
internal fun <T> List<T>.sortedByFoldedName(name: (T) -> String): List<T> {
    if (size < 32) return sortedBy { name(it).lowercase() }
    val entries = ArrayList<FoldedName<T>>(size)
    for (value in this) entries.add(FoldedName(value, name(value).lowercase()))
    entries.sortBy { it.key }
    return entries.map { it.value }
}
