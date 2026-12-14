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
                quota == null || quota.totalBytes <= 0 || quota.usedBytes <= 0 -> null
                quota.usedBytes >= quota.totalBytes -> 0
                elapsed < 86400 -> null
                else -> ((quota.totalBytes - quota.usedBytes).toDouble() / quota.usedBytes * elapsed / 86400.0)
                    .takeIf { it <= next.toEpochDay() - now.toLocalDate().toEpochDay() }?.toInt()
            }
            return QuotaCycle(next, days)
        }
    }
}
