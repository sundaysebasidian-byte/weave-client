package io.weave.client.routing

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import java.time.Instant
import java.time.ZoneId

data class RuleClock(val wall: Long, val elapsed: Long, val boot: Int) {
    init { require(wall > 0 && elapsed >= 0 && boot >= -1) }

    /** A timed rule must have an actual boot identity, not two equal unknown sentinels. */
    fun canCreateDeadline(minutes: Int): Boolean =
        minutes == 0 || boot >= 0 && (minutes == 15 || minutes == 60 || minutes == END_OF_DAY)

    fun deadline(minutes: Int, zone: ZoneId = ZoneId.systemDefault()): Long {
        require(canCreateDeadline(minutes))
        return when (minutes) {
            0 -> 0
            15, 60 -> wall + minutes * 60_000L
            END_OF_DAY -> Instant.ofEpochMilli(wall).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            else -> throw IllegalArgumentException()
        }
    }

    companion object {
        const val END_OF_DAY = -1

        fun now(context: Context): RuleClock {
            val boot = try {
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            } catch (_: SecurityException) { -1 }
            return RuleClock(System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot)
        }
    }
}

fun AppDomainRule.remaining(now: RuleClock): Long {
    if (until == 0L) return Long.MAX_VALUE
    val start = created ?: return (until - now.wall).coerceIn(0, MAX_RULE_DURATION)
    if (start.boot < 0 || now.boot < 0 || now.boot != start.boot || now.elapsed < start.elapsed || now.wall < start.wall) return 0
    return minOf(until - now.wall, until - start.wall - (now.elapsed - start.elapsed)).coerceAtLeast(0)
}

internal const val MAX_RULE_DURATION = 26 * 60 * 60_000L
