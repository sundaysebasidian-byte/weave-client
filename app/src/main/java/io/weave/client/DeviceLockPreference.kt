package io.weave.client

/**
 * Missing preference is the existing opt-out (-1), but unreadable/unknown stored
 * data is not consent to disable or defer authentication. Immediate lock is the
 * safest recoverable choice; the existing secure-device/unlock UI owns recovery.
 */
internal fun readDeviceLockMinutes(read: () -> Int): Int {
    val value = try {
        read()
    } catch (_: ClassCastException) {
        return 0
    }
    return when (value) {
        -1, 0, 1, 5, 15 -> value
        else -> 0
    }
}
