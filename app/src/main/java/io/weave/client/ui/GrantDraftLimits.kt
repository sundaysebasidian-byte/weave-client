package io.weave.client.ui

internal data class GrantDraftLimits(val durationMs: Long, val bytesPerSec: Int)

internal fun grantDraftLimits(minutes: String, kibPerSec: String): GrantDraftLimits? {
    val time = minutes.toIntOrNull()?.takeIf { it in 1..60 } ?: return null
    val rate = kibPerSec.toIntOrNull()?.takeIf { it in 1..20 * 1024 } ?: return null
    return GrantDraftLimits(time * 60_000L, rate * 1024)
}
