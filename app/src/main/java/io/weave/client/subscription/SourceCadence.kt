package io.weave.client.subscription

import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

/** Only local users select these values. The global switch and unmetered constraint always win. */
internal enum class SourceCadence(val hours: Int?, val label: String) {
    INHERIT(null, "跟随服务商建议"), PAUSED(0, "从不"), SIX(6, "6 小时"), DAILY(24, "24 小时"), WEEKLY(168, "7 天");

    fun effective(global: Int, suggested: Int? = null): Int =
        if (global <= 0) 0 else hours ?: suggested?.takeIf(ProfileUpdateInterval::valid) ?: global

    fun due(now: Long, updatedAt: Long?, global: Int, suggested: Int? = null): Boolean {
        val period = effective(global, suggested)
        if (period <= 0) return false
        // Preserve the existing flex window for local schedules. A provider's one-hour
        // recommendation must never turn into a half-hour retry window.
        val flex = if (this == INHERIT && suggested != null && ProfileUpdateInterval.valid(suggested)) 0L
            else TimeUnit.MINUTES.toMillis(30)
        return isScheduledRefreshDue(now, updatedAt, TimeUnit.HOURS.toMillis(period.toLong()) - flex)
    }

    companion object {
        // One periodic job for arbitrary provider intervals, including non-multiples of six.
        fun sharedHours(global: Int, intervals: Sequence<Int>): Int {
            if (global <= 0) return 0
            // Only include the global interval when a source actually uses it. A single
            // seven-hour source should not require hourly wakeups under a 24-hour default.
            var period = 0
            for (hours in intervals) {
                if (!ProfileUpdateInterval.valid(hours)) continue
                var remainder = hours
                while (remainder != 0) {
                    val next = period % remainder
                    period = remainder
                    remainder = next
                }
                if (period == 1) break
            }
            return period.takeIf { it > 0 } ?: global
        }

        /** Null is normal (legacy subscriptions); malformed stored values never enable network work. */
        fun stored(raw: String?) = if (raw == null) INHERIT else entries.find { it.name == raw } ?: PAUSED
        fun schedulerHours(global: Int, overrides: Sequence<SourceCadence>): Int {
            if (global <= 0) return 0
            // Every allowed positive interval is a multiple of six. Preserve the inherited cadence
            // unless an override requires an earlier wakeup.
            var minimum = global
            if (minimum <= SIX.hours!!) return minimum
            for (cadence in overrides) {
                val hours = cadence.effective(global)
                if (hours > 0 && hours < minimum) minimum = hours
                if (minimum == SIX.hours) break
            }
            return minimum
        }
    }
}

/** Read-only evidence from the actual schedule at the instant the settings were read. */
internal data class SourceCadenceMetadata(val updatedAt: Long?, val suggestedHours: Int?)
internal enum class SourceCadenceEligibility { GLOBAL_OFF, PAUSED, CLOCK_UNKNOWN, DUE, WAITING }
internal data class SourceCadenceEvidence(
    val effectiveHours: Int, val eligibility: SourceCadenceEligibility, val unmeteredOnly: Boolean,
)
internal fun SourceCadence.evidence(
    now: Long, metadata: SourceCadenceMetadata, global: Int, unmeteredOnly: Boolean,
): SourceCadenceEvidence {
    val period = effective(global, metadata.suggestedHours)
    val status = when {
        global <= 0 -> SourceCadenceEligibility.GLOBAL_OFF
        period <= 0 -> SourceCadenceEligibility.PAUSED
        now <= 0 -> SourceCadenceEligibility.CLOCK_UNKNOWN
        due(now, metadata.updatedAt, global, metadata.suggestedHours) -> SourceCadenceEligibility.DUE
        else -> SourceCadenceEligibility.WAITING
    }
    return SourceCadenceEvidence(period, status, unmeteredOnly)
}

internal enum class SourceCadenceSubmission { DONE, SAVE_FAILED, SCHEDULE_PENDING }

/** Persist changes before scheduling. A scheduling-only retry must not rewrite the preference. */
internal fun submitSourceCadence(save: (() -> Unit)?, sync: () -> Boolean): SourceCadenceSubmission {
    try {
        save?.invoke()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return SourceCadenceSubmission.SAVE_FAILED
    }
    val accepted = try {
        sync()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
    return if (accepted) SourceCadenceSubmission.DONE else SourceCadenceSubmission.SCHEDULE_PENDING
}

/** Avoid rounded floating-point percentages and overflow at Long.MAX_VALUE. */
internal fun quotaPressure(used: Long, total: Long): QuotaPressure {
    if (total <= 0 || used < 0) return QuotaPressure.UNKNOWN
    if (used >= total) return QuotaPressure.EXHAUSTED
    if (used >= total - total / 10) return QuotaPressure.LOW
    return QuotaPressure.OK
}
internal enum class QuotaPressure { UNKNOWN, OK, LOW, EXHAUSTED }

internal data class SubscriptionAlert(val quota: QuotaPressure, val expiry: ExpiryAlert, val expiryAt: Long?) {
    enum class ExpiryAlert { NONE, SOON, EXPIRED }
    // Contains only threshold states and renewal date; never provider names, URLs, or credentials.
    val key: String? get() = if (quota < QuotaPressure.LOW && expiry == ExpiryAlert.NONE) null
        else "${if (quota == QuotaPressure.UNKNOWN) QuotaPressure.OK else quota}:$expiry:${if (expiry == ExpiryAlert.NONE) 0 else expiryAt ?: 0}"

    /** Advance each threshold separately. A missing header is not evidence of recovery. */
    fun deliver(previousKey: String?, post: (SubscriptionAlert) -> Boolean): String? {
        val before = fromKey(previousKey)
        val nextQuota = if (quota == QuotaPressure.UNKNOWN) before.quota else quota
        val nextExpiry = when {
            expiryAt == null -> before.expiry
            // For the same expiry instant, a wall-clock rollback cannot undo an alert.
            expiryAt == before.expiryAt -> maxOf(expiry, before.expiry)
            else -> expiry
        }
        val nextDate = if (nextExpiry == ExpiryAlert.NONE) null else expiryAt ?: before.expiryAt
        val quotaRose = nextQuota > before.quota
        // A later expiry can already be in the warning window (or past it) by the next poll.
        val renewedAlert = before.expiry == ExpiryAlert.EXPIRED && nextExpiry != ExpiryAlert.NONE &&
            nextDate != null && before.expiryAt != null && nextDate > before.expiryAt
        val expiryRose = nextExpiry > before.expiry || renewedAlert
        val next = SubscriptionAlert(nextQuota, nextExpiry, nextDate)
        if (!quotaRose && !expiryRose) return next.key

        val notice = SubscriptionAlert(if (quotaRose) nextQuota else QuotaPressure.OK,
            if (expiryRose) nextExpiry else ExpiryAlert.NONE, nextDate.takeIf { expiryRose })
        if (post(notice)) return next.key
        // Retry only undelivered rises; a simultaneous recovery on the other axis still rearms it.
        return SubscriptionAlert(if (quotaRose) before.quota else nextQuota,
            if (expiryRose) before.expiry else nextExpiry, if (expiryRose) before.expiryAt else nextDate).key
    }

    companion object {
        private val quiet = SubscriptionAlert(QuotaPressure.OK, ExpiryAlert.NONE, null)

        // Same on-disk format as the old combined-key notifier; upgrading does not replay notices.
        private fun fromKey(key: String?): SubscriptionAlert {
            val fields = key?.split(':', limit = 3) ?: return quiet
            if (fields.size != 3) return quiet
            val quota = QuotaPressure.entries.firstOrNull { it.name == fields[0] && it != QuotaPressure.UNKNOWN } ?: return quiet
            val expiry = ExpiryAlert.entries.firstOrNull { it.name == fields[1] } ?: return quiet
            val date = fields[2].toLongOrNull() ?: return quiet
            if ((expiry == ExpiryAlert.NONE && date != 0L) || (expiry != ExpiryAlert.NONE && date <= 0L)) return quiet
            return SubscriptionAlert(quota, expiry, date.takeIf { it > 0 })
        }

        fun evaluate(used: Long, total: Long, ends: Long?, now: Long): SubscriptionAlert {
            val expiry = when {
                now <= 0 || ends == null || ends <= 0 -> ExpiryAlert.NONE
                ends <= now -> ExpiryAlert.EXPIRED
                ends - now <= TimeUnit.DAYS.toMillis(3) -> ExpiryAlert.SOON
                else -> ExpiryAlert.NONE
            }
            return SubscriptionAlert(quotaPressure(used, total), expiry, ends?.takeIf { now > 0 && it > 0 })
        }
    }
}
