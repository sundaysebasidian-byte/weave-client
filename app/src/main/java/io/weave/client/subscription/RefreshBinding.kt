package io.weave.client.subscription

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Install cleanup on the binding thread before dispatching a cancellable continuation. */
internal suspend fun <T> withRefreshBinding(owner: CoroutineDispatcher, worker: CoroutineDispatcher,
    attach: () -> Unit, detach: () -> Unit, block: suspend () -> T): T = withContext(owner) {
    attach()
    try {
        withContext(worker) { block() }
    } finally {
        detach()
    }
}
