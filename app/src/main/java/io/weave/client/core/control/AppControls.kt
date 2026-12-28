package io.weave.client.core.control

import androidx.compose.runtime.Immutable
import java.time.LocalDate

internal enum class LimitPeriod(val code: Char) {
    DAY('D'), MONTH('M');

    fun key(today: LocalDate): String =
        if (this == DAY) today.toString() else "${today.year}-${today.monthValue.toString().padStart(2, '0')}"
}

/** What the user decided for one app. Everything here is enforced inside Weave's tunnel only. */
@Immutable
internal data class AppControl(
    val packageName: String,
    val offScreen: Boolean = false,
    val metered: Boolean = false,
    /** Needs usage access. Without it the app counts as in the background. */
    val background: Boolean = false,
    val limitBytes: Long = 0,
    val period: LimitPeriod = LimitPeriod.MONTH,
    /** False only reminds. */
    val stopAtLimit: Boolean = true,
    /** The saved row could not be read. It refuses as much as it can until the user looks at it. */
    val damaged: Boolean = false,
) {
    val active: Boolean get() = offScreen || metered || background || limitBytes > 0

    fun encode(): String = listOf(
        "1", (if (offScreen) "S" else "") + (if (metered) "M" else "") + (if (background) "B" else ""),
        limitBytes.toString(), period.code.toString(), if (stopAtLimit) "stop" else "remind",
    ).joinToString(";")

    companion object {
        private val FLAGS = setOf("", "S", "M", "B", "SM", "SB", "MB", "SMB")
        const val MAX_LIMIT = 1L shl 50

        fun decode(packageName: String, raw: Any?): AppControl {
            val broken = AppControl(packageName, offScreen = true, metered = true, damaged = true)
            val parts = (raw as? String)?.split(';') ?: return broken
            if (parts.size != 5 || parts[0] != "1") return broken
            val flags = parts[1]
            val limit = parts[2].toLongOrNull()?.takeIf { it in 0..MAX_LIMIT } ?: return broken
            val period = LimitPeriod.entries.firstOrNull { it.code.toString() == parts[3] } ?: return broken
            val stop = when (parts[4]) { "stop" -> true; "remind" -> false; else -> return broken }
            if (flags !in FLAGS) return broken
            return AppControl(packageName, 'S' in flags, 'M' in flags, 'B' in flags, limit, period, stop).takeIf { it.active } ?: broken
        }
    }
}

@Immutable
internal data class AppControlBook(val apps: List<AppControl> = emptyList(), val nodeAlerts: Boolean = false)

/** [onScreen] holds the UIDs known to have a visible screen; one that is unsure stays out. */
internal data class DeviceState(val offScreen: Boolean, val metered: Boolean, val onScreen: Set<Int> = emptySet())

/** One app as the core knows it. */
internal data class CoreAppPolicy(
    val uid: Int, val block: Boolean, val meter: Boolean = false, val offset: Long = 0, val limit: Long = 0,
)

/**
 * A nonempty policy asks the existing core hook for the original socket pair, even for fake IP.
 * With no limits installed, use Weave's own UID without a block, meter or quota. This transient
 * entry goes only to the core, never to the settings, routing exclusions or usage ledger.
 */
internal fun List<CoreAppPolicy>.withLiveOwners(observe: Boolean, ownUid: Int): List<CoreAppPolicy> =
    if (observe && isEmpty() && ownUid > 0) listOf(CoreAppPolicy(ownUid, block = false)) else this

internal data class LimitAlert(val packageName: String, val percent: Int, val used: Long, val limit: Long, val stopped: Boolean)

/** Usage in one period, as saved on disk. */
internal data class SavedUsage(val period: String, val used: Long, val alerted: Int) {
    fun encode() = "$period;$used;$alerted"

    companion object {
        fun decode(raw: Any?): SavedUsage? {
            val parts = (raw as? String)?.split(';')?.takeIf { it.size == 3 } ?: return null
            val used = parts[1].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val alerted = parts[2].toIntOrNull()?.takeIf { it in 0..100 } ?: return null
            return SavedUsage(parts[0], used, alerted)
        }
    }
}

/**
 * Turns the core's byte counters into usage per period.
 *
 * The core counts per UID from the start of the process and never goes back, so only differences
 * between two readings are added. Apps that share a UID share its counter.
 */
internal class AppControlLedger(saved: Map<String, SavedUsage> = emptyMap()) {
    private class Row(var period: String, var used: Long, var alerted: Int) {
        var counted: Long? = null
        var uid = 0
    }

    private val rows = HashMap<String, Row>()
    private val restored = HashMap(saved)

    fun saved(): Map<String, SavedUsage> = restored + rows.mapValues { (_, row) -> SavedUsage(row.period, row.used, row.alerted) }
    fun used(packageName: String): Long = rows[packageName]?.used ?: 0

    /** False while the counter that an app starts from is still unknown. */
    fun ready(apps: Map<AppControl, Int>): Boolean =
        apps.all { (app, uid) -> app.limitBytes == 0L ||
            rows[app.packageName]?.takeIf { it.uid == uid }?.counted != null }

    /**
     * Adds what was counted since the last reading and returns the reminders that became due.
     * [listed] also holds limited apps that have no UID right now, as during an update.
     */
    fun observe(
        apps: Map<AppControl, Int>, counted: Map<Int, Long>, today: LocalDate, listed: Collection<AppControl> = apps.keys,
    ): List<LimitAlert> {
        val kept = hashSetOf<String>()
        for (app in listed) if (app.limitBytes > 0) kept += app.packageName
        rows.keys.retainAll(kept)
        restored.keys.retainAll(kept)
        val alerts = ArrayList<LimitAlert>()
        // The supplied date is immutable and the ledger has only two period kinds.
        // Compute each formatted key once, lazily so unused kinds allocate nothing.
        var dayKey: String? = null
        var monthKey: String? = null
        for ((app, uid) in apps) {
            if (app.limitBytes <= 0L) continue
            val period = when (app.period) {
                LimitPeriod.DAY -> dayKey ?: LimitPeriod.DAY.key(today).also { dayKey = it }
                LimitPeriod.MONTH -> monthKey ?: LimitPeriod.MONTH.key(today).also { monthKey = it }
            }
            val row = rows.getOrPut(app.packageName) {
                val old = restored.remove(app.packageName)
                Row(old?.period ?: period, old?.used ?: 0, old?.alerted ?: 0)
            }
            if (row.uid != uid) {
                row.uid = uid
                row.counted = null
            }
            counted[uid]?.takeIf { it >= 0 }?.let { now ->
                row.counted?.let { before ->
                    if (now > before) {
                        val delta = now - before
                        row.used = if (delta > Long.MAX_VALUE - row.used) Long.MAX_VALUE else row.used + delta
                    }
                }
                row.counted = now
            }
            if (row.period != period) {
                row.period = period
                row.used = 0
                row.alerted = 0
            }
            val reached = when {
                row.used >= app.limitBytes -> 100
                row.used >= (app.limitBytes * 4 + 4) / 5 -> 80
                else -> 0
            }
            if (reached <= row.alerted) {
                // A raised limit makes the same reminder useful again.
                row.alerted = reached
                continue
            }
            row.alerted = reached
            alerts += LimitAlert(app.packageName, reached, row.used, app.limitBytes, reached == 100 && app.stopAtLimit)
        }
        return alerts
    }

    private class Aggregate {
        var block = false
        var meter = false
        var remaining = Long.MAX_VALUE
        var offset = 0L
        var limit = 0L
    }

    /** Apps with one UID cannot be told apart, so the strictest of their settings holds for all. */
    fun policy(apps: Map<AppControl, Int>, state: DeviceState): List<CoreAppPolicy> {
        val byUid = HashMap<Int, Aggregate>()
        for ((app, uid) in apps) {
            val aggregate = byUid.getOrPut(uid) { Aggregate() }
            if (!aggregate.block && (app.offScreen && state.offScreen || app.metered && state.metered ||
                        app.background && uid !in state.onScreen)) aggregate.block = true
            if (app.limitBytes <= 0L) continue
            aggregate.meter = true
            if (!app.stopAtLimit) continue
            val row = rows[app.packageName]?.takeIf { it.uid == uid } ?: continue
            val counted = row.counted ?: continue
            val remaining = app.limitBytes - row.used
            // First entry wins exact ties, as minByOrNull did.
            if (aggregate.limit == 0L || remaining < aggregate.remaining) {
                aggregate.remaining = remaining
                aggregate.offset = row.used - counted
                aggregate.limit = app.limitBytes
            }
        }
        return byUid.map { (uid, row) ->
            CoreAppPolicy(uid, row.block, row.meter, row.offset, row.limit)
        }.sortedBy { it.uid }
    }

    companion object {
        fun encode(apps: List<CoreAppPolicy>, watchNodes: Boolean, watchEpoch: Long): String = buildString {
            append("{\"apps\":[")
            var first = true
            for (app in apps) {
                if (first) first = false else append(',')
                append("{\"uid\":").append(app.uid)
                append(",\"block\":").append(app.block)
                append(",\"meter\":").append(app.meter)
                append(",\"offset\":").append(app.offset)
                append(",\"limit\":").append(app.limit).append('}')
            }
            append("],\"watch\":").append(watchNodes).append(",\"watchEpoch\":").append(watchEpoch).append('}')
        }
    }
}
