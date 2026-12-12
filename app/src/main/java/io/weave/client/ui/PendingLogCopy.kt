package io.weave.client.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Main owns the copy action. Clearing or changing levels retires the previous snapshot. */
internal class PendingLogCopy(private val scope: CoroutineScope, private val busy: (Boolean) -> Unit) {
    private var current: Job? = null

    fun start(redact: suspend CoroutineScope.() -> String, publish: (String) -> Unit) {
        if (current != null) return
        val request = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val text = withContext(Dispatchers.Default, redact)
                ensureActive()
                publish(text)
            } finally {
                if (current === coroutineContext[Job]) {
                    current = null
                    busy(false)
                }
            }
        }
        current = request
        busy(true)
        request.start()
    }

    fun cancel() {
        val previous = current ?: return
        current = null
        previous.cancel()
        busy(false)
    }
}
