package io.weave.client.ui

import io.weave.client.domain.Subscription
import io.weave.client.subscription.SubscriptionReviewRequiredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One immutable outcome list with the counters for that same point in the batch. */
internal data class SubscriptionBatchProgress(
    val results: List<SubscriptionRefreshResult> = emptyList(),
    val completed: Int = 0,
    val failed: Int = 0,
    val reviewCount: Int = 0,
)

/** The batch fills each slot once, before publishing it. An earlier receipt can never see a later slot. */
internal class ResultPrefix(
    private val rows: Array<SubscriptionRefreshResult?>,
    private val positions: Map<String, Int>,
    override val size: Int,
    val reviewCount: Int,
) : AbstractList<SubscriptionRefreshResult>(), RandomAccess {
    fun lookup(id: String): SubscriptionRefreshResult? {
        // selectTargets deduplicates IDs. Keep last-receipt semantics for direct callers too.
        if (positions.size != rows.size) return lastOrNull { it.subscriptionId == id }
        val index = positions[id] ?: return null
        return if (index < size) get(index) else null
    }

    override fun get(index: Int): SubscriptionRefreshResult {
        if (index !in 0 until size) throw IndexOutOfBoundsException("index=$index, size=$size")
        return checkNotNull(rows[index])
    }
}

/** A small, fakeable refresh seam. It never decrypts sources or retains exception text. */
internal object SubscriptionRefreshBatch {
    fun selectTargets(
        subscriptions: List<Subscription>,
        remoteIds: Set<String>,
        requestedIds: Set<String>?,
    ): List<Subscription> {
        val limit = minOf(remoteIds.size, requestedIds?.size ?: remoteIds.size)
        if (limit == 0) return emptyList()
        val seen = HashSet<String>()
        return buildList {
            for (subscription in subscriptions) {
                val id = subscription.id
                if (subscription.remote && id in remoteIds && (requestedIds == null || id in requestedIds) && seen.add(id)) {
                    add(subscription)
                    if (size == limit) break
                }
            }
        }
    }

    suspend fun run(
        targets: List<Subscription>,
        refresh: suspend (String) -> Unit,
        onUpdated: suspend (String) -> Unit,
        onProgress: (current: Subscription?, progress: SubscriptionBatchProgress) -> Unit,
    ): SubscriptionBatchProgress {
        var progress = SubscriptionBatchProgress()
        val receipts = arrayOfNulls<SubscriptionRefreshResult>(targets.size)
        // Index once per batch. The size of each published prefix gates access to later slots.
        val positions = HashMap<String, Int>(targets.size)
        targets.forEachIndexed { index, target -> positions[target.id] = index }
        for (subscription in targets) {
            currentCoroutineContext().ensureActive()
            onProgress(subscription, progress)
            currentCoroutineContext().ensureActive()
            var reviewRequired = false
            val succeeded = try {
                refresh(subscription.id)
                currentCoroutineContext().ensureActive()
                onUpdated(subscription.id)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SubscriptionReviewRequiredException) {
                reviewRequired = true
                false
            } catch (_: Exception) {
                false
            }
            // A provider may return or throw a non-cancellation exception after the
            // owner was cancelled. Do not publish an unowned outcome; the ViewModel's
            // durable committed ledger reconciles completed writes in its finally.
            currentCoroutineContext().ensureActive()
            val outcome = SubscriptionRefreshResult(subscription.id, subscription.name, succeeded, reviewRequired)
            // Fixed bounds preserve every published snapshot without copying all earlier receipts.
            val index = progress.results.size
            receipts[index] = outcome
            val reviews = progress.reviewCount + if (outcome.reviewRequired) 1 else 0
            val results = ResultPrefix(receipts, positions, index + 1, reviews)
            progress = SubscriptionBatchProgress(
                results = results,
                completed = progress.completed + if (outcome.succeeded) 1 else 0,
                failed = progress.failed + if (!outcome.succeeded && !outcome.reviewRequired) 1 else 0,
                reviewCount = reviews,
            )
            onProgress(null, progress)
        }
        return progress
    }
}
