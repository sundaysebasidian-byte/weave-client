package io.weave.client.core.diagnostics

private val revisionToken = Regex("(?:[a-fA-F0-9]{7}|[a-fA-F0-9]{40})")

/** Whitelist only the audited identifier forms; the result still comes from the core. */
internal fun parseMihomoRevision(meta: Any?, reported: Any?): String? {
    if (meta != true) return null
    return (reported as? String)?.takeIf(revisionToken::matches)?.lowercase()
}

internal fun matchesBundledCoreStamp(pinnedCommit: String, reported: String): Boolean =
    (reported.length == 7 || reported.length == 40) && pinnedCommit.take(reported.length) == reported
