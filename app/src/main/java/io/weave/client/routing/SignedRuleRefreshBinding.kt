package io.weave.client.routing

import io.weave.client.subscription.withRefreshBinding
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Hold the core reference only while this signed-rule refresh actually owns it. */
internal suspend fun withSignedRuleRefreshBinding(
    owner: CoroutineDispatcher,
    worker: CoroutineDispatcher,
    attach: () -> Unit,
    detach: () -> Unit,
    publish: () -> Unit,
    refresh: suspend (() -> Unit) -> Unit,
) {
    // Install detach on the owner thread before the cancellable return to the worker.
    withRefreshBinding(owner, worker, attach, detach) {
        var changed = false
        try {
            refresh { changed = true }
        } finally {
            if (changed) {
                // A committed rule generation must be reflected even if the job was stopped.
                // The outer binding's finally still detaches if publication/reload throws.
                withContext(NonCancellable + owner) { publish() }
            }
        }
    }
}
