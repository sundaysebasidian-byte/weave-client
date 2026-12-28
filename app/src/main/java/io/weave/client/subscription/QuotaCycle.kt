package io.weave.client.subscription

import io.weave.client.domain.SubscriptionQuota
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZonedDateTime

internal data class QuotaCycle(val reset: LocalDate, val daysRemaining: Int?) {
    companion object {
        fun forecast(day: Int, quota: SubscriptionQuota?, now: ZonedDateTime): QuotaCycle? {
            if (day !in 1..31) return null
            fun boundary(month: YearMonth) = month.atDay(minOf(day, month.lengthOfMonth()))
            val month = YearMonth.from(now)
            val current = if (boundary(month) > now.toLocalDate()) month.minusMonths(1) else month
            val next = boundary(current.plusMonths(1))
            val elapsed = now.toEpochSecond() - boundary(current).atStartOfDay(now.zone).toEpochSecond()
            val days = when {
                quota == null || quota.incompleteCounters || quota.totalBytes <= 0 || quota.usedBytes <= 0 -> null
                quota.usedBytes >= quota.totalBytes -> 0
                elapsed < 86400 -> null
                else -> {
                    // Compare instants before rounding: the last calendar day may have only minutes left,
                    // and a cycle spanning a daylight-saving transition need not contain whole days.
                    val untilReset = next.atStartOfDay(now.zone).toEpochSecond() - now.toEpochSecond()
                    val untilEmpty = (quota.totalBytes - quota.usedBytes).toDouble() / quota.usedBytes * elapsed
                    if (untilEmpty <= untilReset) (untilEmpty / 86400.0).toInt() else null
                }
            }
            return QuotaCycle(next, days)
        }
    }
}
