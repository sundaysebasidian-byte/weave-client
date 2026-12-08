package io.weave.client.subscription

import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

/** Only local users select these values. The global switch and unmetered constraint always win. */
internal enum class SourceCadence(val hours: Int?, val label: String) {
    INHERIT(null, "跟随全局"), PAUSED(0, "暂停"), SIX(6, "6 h"), DAILY(24, "24 h"), WEEKLY(168, "7 天");

    fun effective(global: Int): Int = if (global <= 0) 0 else hours ?: global

    fun due(now: Long, updatedAt: Long?, global: Int): Boolean {
        val period = effective(global)
        if (period == 0 || now <= 0) return false
        val interval = TimeUnit.HOURS.toMillis(period.toLong()) - TimeUnit.MINUTES.toMillis(30)
        return updatedAt == null || updatedAt > now || now - interval >= updatedAt
    }

    companion object {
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

    fun deliver(previousKey: String?, post: (SubscriptionAlert) -> Boolean): String? =
        deliver(previousKey, 0L, post)

    /** Advance each threshold separately. A missing header is not evidence of recovery. */
    fun deliver(previousKey: String?, now: Long, post: (SubscriptionAlert) -> Boolean): String? {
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
        val oldEnd = before.expiryAt
        val renewedAlert = oldEnd != null && (before.expiry == ExpiryAlert.EXPIRED || oldEnd <= now) &&
            nextExpiry != ExpiryAlert.NONE && nextDate != null && nextDate > oldEnd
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
