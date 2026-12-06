package io.weave.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A fresh local UI request, never reused after cancel or resume. */
internal class BrowserProbeRequest {
    fun canPublish(
        active: BrowserProbeRequest?,
        expectedRevision: Long,
        currentRevision: Long,
    ): Boolean = this === active && expectedRevision == currentRevision
}


// The app and its isolated device tests share the same request ownership.
internal class BrowserProbeSession {
    var request by mutableStateOf<BrowserProbeRequest?>(null)
        private set
    var result by mutableStateOf<BrowserPrivacyResult?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun clear() {
        request = null
        result = null
        error = null
    }

    fun cancelPending() {
        if (request != null) clear()
    }

    fun start(pathAvailable: Boolean, noPathMessage: String) {
        clear()
        if (pathAvailable) request = BrowserProbeRequest() else error = noPathMessage
    }

    fun finish(
        expected: BrowserProbeRequest?,
        expectedRevision: Long,
        currentRevision: Long,
        pathAvailable: () -> Boolean,
        noPathMessage: String,
        result: BrowserPrivacyResult? = null,
        error: String? = null,
    ) {
        if (expected?.canPublish(request, expectedRevision, currentRevision) != true) return
        val pathValid = pathAvailable()
        clear()
        if (pathValid) {
            this.result = result
            this.error = error
        } else {
            this.error = noPathMessage
        }
    }
}
