package io.weave.client.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Build only on a background dispatcher. Publish or report failure on the caller's context. */
internal suspend fun prepareDiagnosticExportDraft(
    build: () -> String,
    publish: (String) -> Unit,
    failure: () -> Unit,
) {
    val draft = try {
        withContext(Dispatchers.Default) { build() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        failure()
        return
    }
    currentCoroutineContext().ensureActive()
    publish(draft)
}
