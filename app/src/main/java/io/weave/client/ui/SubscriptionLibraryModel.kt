package io.weave.client.ui

import io.weave.client.domain.Subscription

internal enum class SubscriptionSourceFilter { ALL, REMOTE, LOCAL }

internal enum class SubscriptionExpiryStatus { UNKNOWN, ACTIVE, EXPIRING_SOON, EXPIRED }

private const val EXPIRING_SOON_WINDOW_MILLIS = 7L * 24 * 60 * 60 * 1000

/** Keep an active filter editable when replacement or refresh shrinks an open detail list. */
internal fun shouldShowSubscriptionNodeSearch(nodeCount: Int, query: String): Boolean =
    nodeCount > 8 || query.isNotBlank()

/**
 * Narrows the list by source and by case-insensitive name terms. A blank query keeps
 * every name. The original objects and their order are returned untouched.
 */
internal fun filterSubscriptions(
    subscriptions: List<Subscription>,
    query: String,
    source: SubscriptionSourceFilter,
): List<Subscription> {
    return projectSubscriptions(subscriptions, query.trim(), source) {}.rows
}

/** All presentation numbers describe the very same filtered snapshot as the rendered cards. */
internal data class SubscriptionProjection(
    val rows: List<Subscription>, val nodeCount: Long, val hasTimeLabels: Boolean,
)

internal fun Subscription.hasTimeLabel(): Boolean =
    updatedAtMillis != null || (quota?.expireAtMillis ?: 0) > 0

internal enum class PlanState {
    ANY, ENABLED, DISABLED, SOON, EXPIRED, LOW;

    fun matches(row: Subscription, now: Long): Boolean = when (this) {
        ANY -> true
        ENABLED -> row.enabled
        DISABLED -> !row.enabled
        SOON -> subscriptionExpiryStatus(row.quota?.expireAtMillis, now) == SubscriptionExpiryStatus.EXPIRING_SOON
        EXPIRED -> subscriptionExpiryStatus(row.quota?.expireAtMillis, now) == SubscriptionExpiryStatus.EXPIRED
        LOW -> row.quota?.run { !incompleteCounters && totalBytes > 0 && usedBytes >= totalBytes - totalBytes / 10 } == true
    }
}

internal enum class PlanOrder { ORIGINAL, EXPIRY, REMAINING, UPDATED, NODES }

internal data class PlanOptions(
    val state: PlanState = PlanState.ANY,
    val order: PlanOrder = PlanOrder.ORIGINAL,
)

internal val Subscription.remainingBytes: Long?
    get() = quota?.takeIf { !it.incompleteCounters && it.totalBytes > 0 && it.usedBytes >= 0 }
        ?.run { totalBytes - usedBytes.coerceAtMost(totalBytes) }

internal fun projectSubscriptions(
    subscriptions: List<Subscription>, term: String, source: SubscriptionSourceFilter,
    options: PlanOptions = PlanOptions(), now: Long = System.currentTimeMillis(),
    checkActive: () -> Unit,
): SubscriptionProjection {
    val terms = if (term.isEmpty()) null else WeaveSearchTerms(term).takeUnless { it.empty }
    val matches = if (options == PlanOptions() && terms == null && source == SubscriptionSourceFilter.ALL) null else ArrayList<Subscription>()
    var nodes = 0L
    var timed = false
    subscriptions.forEachIndexed { index, row ->
        if (index % 128 == 0) checkActive()
        if ((source == SubscriptionSourceFilter.ALL || row.remote == (source == SubscriptionSourceFilter.REMOTE)) &&
            options.state.matches(row, now) && (terms == null || terms.matchesOne(row.name))) {
            matches?.add(row)
            nodes += row.nodeCount.toLong()
            timed = timed || row.hasTimeLabel()
        }
    }
    checkActive()
    when (options.order) {
        PlanOrder.ORIGINAL -> Unit
        PlanOrder.EXPIRY -> matches?.sortWith(compareBy(nullsLast<Long>()) { it.quota?.expireAtMillis?.takeIf { t -> t > 0 } })
        PlanOrder.REMAINING -> matches?.sortWith(remainingQuotaOrder)
        PlanOrder.UPDATED -> matches?.sortByDescending { it.updatedAtMillis }
        PlanOrder.NODES -> matches?.sortByDescending { it.nodeCount }
    }
    return SubscriptionProjection(matches ?: subscriptions, nodes, timed)
}

/** Nonnegative remaining is a real key; -1 is the only unknown sentinel. */
private fun remainingQuotaKey(row: Subscription): Long {
    val quota = row.quota ?: return -1
    if (quota.incompleteCounters || quota.totalBytes <= 0 || quota.usedBytes < 0) return -1
    return quota.totalBytes - quota.usedBytes.coerceAtMost(quota.totalBytes)
}

private val remainingQuotaOrder = Comparator<Subscription> { a, b ->
    val left = remainingQuotaKey(a)
    val right = remainingQuotaKey(b)
    when {
        left < 0 -> if (right < 0) 0 else 1
        right < 0 -> -1
        else -> left.compareTo(right)
    }
}

/** Pure: the caller supplies the clock. A missing or nonpositive expiry says nothing about the plan. */
internal fun subscriptionExpiryStatus(expireAtMillis: Long?, nowMillis: Long): SubscriptionExpiryStatus {
    if (expireAtMillis == null || expireAtMillis <= 0L) return SubscriptionExpiryStatus.UNKNOWN
    if (expireAtMillis <= nowMillis) return SubscriptionExpiryStatus.EXPIRED
    // Compare against a clamped limit instead of subtracting, so extreme clocks cannot overflow.
    val soonLimit = if (nowMillis > Long.MAX_VALUE - EXPIRING_SOON_WINDOW_MILLIS) {
        Long.MAX_VALUE
    } else {
        nowMillis + EXPIRING_SOON_WINDOW_MILLIS
    }
    return if (expireAtMillis <= soonLimit) SubscriptionExpiryStatus.EXPIRING_SOON else SubscriptionExpiryStatus.ACTIVE
}

/** Match the most recent outcome for each ID, including when a list repeats an ID. */
internal fun indexSubscriptionRefreshResults(
    results: List<SubscriptionRefreshResult>,
): Map<String, SubscriptionRefreshResult> = results.associateBy { it.subscriptionId }

/** Progress snapshots share a bounded index. Ordinary lists still use the latest receipt. */
internal fun subscriptionRefreshLookup(
    results: List<SubscriptionRefreshResult>,
): (String) -> SubscriptionRefreshResult? = if (results is ResultPrefix) results::lookup
    else indexSubscriptionRefreshResults(results)::get

internal fun List<Subscription>.refreshableIds(): Set<String> = buildSet {
    for (row in this@refreshableIds) if (row.enabled && row.remote) add(row.id)
}

internal data class SubscriptionTotals(val remaining: Long?, val fraction: Float, val expiry: Long?)

/** Expiry and traffic are independent. Never offset one exhausted plan against another. */
internal fun subscriptionTotals(rows: List<Subscription>, now: Long): SubscriptionTotals? {
    if (rows.size < 2) return null
    var remaining = 0L
    var total = 0.0
    var available = 0.0
    var upcoming: Long? = null
    var expired: Long? = null
    for (row in rows) {
        val quota = row.quota ?: continue
        quota.expireAtMillis?.takeIf { it > 0 }?.let {
            if (it > now) upcoming = minOf(upcoming ?: it, it)
            else expired = maxOf(expired ?: it, it)
        }
        if (quota.incompleteCounters) continue
        val left = row.remainingBytes ?: continue
        remaining += minOf(left, Long.MAX_VALUE - remaining)
        available += left.toDouble()
        total += quota.totalBytes.toDouble()
    }
    val expiry = upcoming ?: expired
    if (total == 0.0 && expiry == null) return null
    return SubscriptionTotals(remaining.takeIf { total > 0 }, if (total > 0) (available / total).toFloat() else 0f, expiry)
}
