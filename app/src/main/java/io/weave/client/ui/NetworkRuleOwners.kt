package io.weave.client.ui

/**
 * A per-app network rule needs a UID that belongs to that app alone. [packagesOf] returns null for an
 * app that is no longer installed: its rule is skipped when the tunnel starts, so it must not keep
 * the rest of the page from being saved.
 */
internal fun ruleOwnersIdentified(
    apps: List<String>, blocked: Set<String>, packagesOf: (String) -> List<String>?,
): Boolean = apps.distinct().all { name ->
    val owners = packagesOf(name) ?: return@all true
    name !in blocked && owners.singleOrNull() == name
}
