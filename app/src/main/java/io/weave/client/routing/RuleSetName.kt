package io.weave.client.routing

/** The existing 60 UTF-16-unit name limit must not split a supplementary display character. */
internal fun clipRuleSetName(value: String): String {
    val clipped = value.take(60)
    return if (clipped.lastOrNull()?.isHighSurrogate() == true) clipped.dropLast(1) else clipped
}
