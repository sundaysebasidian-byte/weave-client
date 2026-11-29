package io.weave.client.ui

import kotlinx.coroutines.delay

/** Android may recreate the Activity after a locale change; leaving cancels the observation. */
internal suspend fun observeLanguageTap(confirm: suspend () -> Boolean): Boolean {
    repeat(5) {
        delay(200)
        if (confirm()) return true
    }
    return false
}
