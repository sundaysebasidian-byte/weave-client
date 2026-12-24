package io.weave.client.ui

internal const val MAX_GRANT_MINUTES = (io.weave.client.data.LanShareGrantStore.MAX_DURATION_MS / 60_000).toInt()

internal data class GrantDraftLimits(val durationMs: Long, val bytesPerSec: Int)

internal fun grantDraftLimits(minutes: String, kibPerSec: String): GrantDraftLimits? {
    val time = minutes.toIntOrNull()?.takeIf { it in 1..MAX_GRANT_MINUTES } ?: return null
    val rate = kibPerSec.toIntOrNull()?.takeIf { it in 1..20 * 1024 } ?: return null
    return GrantDraftLimits(time * 60_000L, rate * 1024)
}

/** Unit symbols, the same in every language of the app. */
internal fun grantDuration(minutes: Int): String = when {
    minutes >= 1_440 && minutes % 1_440 == 0 -> "${minutes / 1_440} d"
    minutes >= 60 && minutes % 60 == 0 -> "${minutes / 60} h"
    else -> "$minutes min"
}
