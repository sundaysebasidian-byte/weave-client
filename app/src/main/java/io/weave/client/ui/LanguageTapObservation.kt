package io.weave.client.ui

import kotlinx.coroutines.delay

/** Android may recreate the Activity after a locale change; leaving cancels the observation. */
internal suspend fun observeLanguageTap(
    wait: suspend (Long) -> Unit = { delay(it) },
    confirm: suspend () -> Boolean,
): Boolean {
    repeat(5) {
        wait(200)
        if (confirm()) return true
    }
    return false
}
