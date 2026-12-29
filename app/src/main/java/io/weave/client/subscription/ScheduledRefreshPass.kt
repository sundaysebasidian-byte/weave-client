package io.weave.client.subscription

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Keep a scheduled pass's progress and retry decisions owned by its current coroutine. */
internal suspend fun <Source> runScheduledRefreshPass(
    sources: List<Source>,
    refresh: suspend (Source) -> AutoRefreshOutcome?,
    updated: (Source, AutoRefreshOutcome.Updated) -> Unit,
    needsReview: (Source, AutoRefreshOutcome.NeedsReview) -> Unit,
    conclude: (Int) -> Unit,
    reload: () -> Unit,
) {
    var failed = 0
    var applied = false
    try {
        for (source in sources) {
            currentCoroutineContext().ensureActive()
            val outcome = try {
                refresh(source)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                failed++
                null
            }
            // A returned runtime update is already committed. Retain its reload
            // even when the owner was cancelled before it could publish progress.
            if (outcome is AutoRefreshOutcome.Updated && outcome.runtimeChanged) applied = true
            currentCoroutineContext().ensureActive()
            when (outcome) {
                is AutoRefreshOutcome.Updated -> updated(source, outcome)
                is AutoRefreshOutcome.NeedsReview -> needsReview(source, outcome)
                null -> Unit
            }
        }
        currentCoroutineContext().ensureActive()
        conclude(failed)
    } finally {
        if (applied) reload()
    }
}
