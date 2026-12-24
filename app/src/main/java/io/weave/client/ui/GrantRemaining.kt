package io.weave.client.ui

/** Elapsed-time countdown; round positive fractions up, and pad without a Formatter per tick. */
internal fun formatGrantRemaining(remainingMs: Long): String {
    if (remainingMs <= 0) return "0:00"
    val seconds = 1L + (remainingMs - 1L) / 1_000L
    val days = seconds / 86_400L
    val hours = seconds / 3_600L % 24
    val minutes = seconds / 60L % 60
    val rest = seconds % 60
    return buildString {
        if (days > 0) append(days).append(" d ")
        if (days > 0 || hours > 0) {
            append(hours).append(':')
            if (minutes < 10) append('0')
        }
        append(minutes).append(':')
        if (rest < 10) append('0')
        append(rest)
    }
}
