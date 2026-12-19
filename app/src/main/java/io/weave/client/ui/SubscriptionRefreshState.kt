package io.weave.client.ui

import androidx.compose.runtime.Immutable
import io.weave.client.domain.Subscription

/** Provider names and opaque IDs only. Never retain URLs or raw exception messages here. */
@Immutable
data class SubscriptionRefreshResult(
    val subscriptionId: String,
    val name: String,
    val succeeded: Boolean,
    val reviewRequired: Boolean = false,
)

@Immutable
data class SubscriptionRefreshState(
    val running: Boolean = false,
    val total: Int = 0,
    val completed: Int = 0,
    val failed: Int = 0,
    val currentName: String? = null,
    val message: String? = null,
    val currentId: String? = null,
    val results: List<SubscriptionRefreshResult> = emptyList(),
    val canCancel: Boolean = false,
) {
    val failedIds: Set<String> get() = buildSet {
        for (result in results) {
            if (result.succeeded || result.reviewRequired) remove(result.subscriptionId)
            else add(result.subscriptionId)
        }
    }
    internal val persistentNotice: String? get() = when (message) {
        SavedDetailsRefreshWarning, ReloadRequestWarning, "已停止订阅刷新" -> message
        else -> null
    }
    val reviewCount: Int get() = (results as? ResultPrefix)?.reviewCount ?: results.count { it.reviewRequired }
}

/** Reconcile only completed attempts. An unfinished batch reports its own progress. */
internal fun SubscriptionRefreshState.forLibrary(
    subscriptions: List<Subscription>,
    previous: List<SubscriptionRefreshResult> = emptyList(),
): SubscriptionRefreshState {
    if (running || (previous.isEmpty() && results.isEmpty())) return this
    val latest = LinkedHashMap<String, SubscriptionRefreshResult>()
    previous.associateByTo(latest) { it.subscriptionId }
    results.associateByTo(latest) { it.subscriptionId }
    val names = HashMap<String, String>()
    for (source in subscriptions) {
        if (source.remote && source.id in latest) names[source.id] = source.name
    }
    val current = latest.values.mapNotNull { result ->
        val name = names[result.subscriptionId] ?: return@mapNotNull null
        if (name == result.name) result else result.copy(name = name)
    }
    if (current.isEmpty()) return SubscriptionRefreshState(message = persistentNotice)
    if (current == results) return this
    val removed = latest.size != current.size
    return copy(
        results = current,
        total = current.size,
        completed = current.count { it.succeeded },
        failed = current.count { !it.succeeded && !it.reviewRequired },
        message = if (removed || results.size > current.size) persistentNotice else message,
    )
}

/** A callback from an older notice can never add newer failures or become a refresh-all. */
internal fun SubscriptionRefreshState.remainingFailures(requested: Set<String>): Set<String> =
    if (running || requested.isEmpty()) emptySet() else failedIds.intersect(requested)

/** The review receipt comes from the saved write, not a later read-back of subscription details. */
internal fun SubscriptionRefreshState.withCommittedUpdate(id: String, message: String): SubscriptionRefreshState {
    if (results.none { it.subscriptionId == id }) return this
    var succeeded = 0
    var failures = 0
    val updated = results.map { item ->
        val outcome = if (item.subscriptionId == id) item.copy(succeeded = true, reviewRequired = false) else item
        if (outcome.succeeded) succeeded++
        else if (!outcome.reviewRequired) failures++
        outcome
    }
    return copy(
        results = updated,
        completed = succeeded,
        failed = failures,
        message = message,
    )
}
