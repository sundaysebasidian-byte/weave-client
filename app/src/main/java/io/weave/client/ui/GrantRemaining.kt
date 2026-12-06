package io.weave.client.ui

/** Elapsed-time countdown; round positive fractions up, and pad without a Formatter per tick. */
internal fun formatGrantRemaining(remainingMs: Long): String {
    if (remainingMs <= 0) return "0:00"
    val seconds = 1L + (remainingMs - 1L) / 1_000L
    val hours = seconds / 3_600L
    val minutes = seconds / 60L % 60
    val rest = seconds % 60
    return buildString {
        if (hours > 0) {
            append(hours).append(':')
            if (minutes < 10) append('0')
        }
        append(minutes).append(':')
        if (rest < 10) append('0')
        append(rest)
    }
}
