package io.weave.client.core.control
import java.time.LocalDate
internal class PriorLedger(saved: Map<String, SavedUsage> = emptyMap()) {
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
        apps.keys.all { it.limitBytes == 0L || rows[it.packageName]?.counted != null }

    /**
     * Adds what was counted since the last reading and returns the reminders that became due.
     * [listed] also holds limited apps that have no UID right now, as during an update.
     */
    fun observe(
        apps: Map<AppControl, Int>, counted: Map<Int, Long>, today: LocalDate, listed: Collection<AppControl> = apps.keys,
    ): List<LimitAlert> {
        val limited = apps.filterKeys { it.limitBytes > 0 }
        val kept = listed.filter { it.limitBytes > 0 }.mapTo(hashSetOf()) { it.packageName }
        rows.keys.retainAll(kept)
        restored.keys.retainAll(kept)
        return limited.mapNotNull { (app, uid) ->
            val period = app.period.key(today)
            val row = rows.getOrPut(app.packageName) {
                val old = restored.remove(app.packageName)
                Row(old?.period ?: period, old?.used ?: 0, old?.alerted ?: 0)
            }
            if (row.uid != uid) {
                row.uid = uid
                row.counted = null
            }
            counted[uid]?.let { now ->
                row.counted?.let { before -> if (now > before) row.used += now - before }
                row.counted = now
            }
            if (row.period != period) {
                row.period = period
                row.used = 0
                row.alerted = 0
            }
            val reached = when {
                row.used >= app.limitBytes -> 100
                row.used >= app.limitBytes / 5 * 4 -> 80
                else -> 0
            }
            if (reached <= row.alerted) {
                // A raised limit makes the same reminder useful again.
                row.alerted = reached
                return@mapNotNull null
            }
            row.alerted = reached
            LimitAlert(app.packageName, reached, row.used, app.limitBytes, reached == 100 && app.stopAtLimit)
        }
    }

    /** Apps with one UID cannot be told apart, so the strictest of their settings holds for all. */
    fun policy(apps: Map<AppControl, Int>, state: DeviceState): List<CoreAppPolicy> =
        apps.entries.groupBy({ it.value }, { it.key }).map { (uid, group) ->
            val metered = group.filter { it.limitBytes > 0 }
            val stopping = metered.filter { it.stopAtLimit && rows[it.packageName]?.counted != null }
                .minByOrNull { it.limitBytes - used(it.packageName) }
            CoreAppPolicy(
                uid = uid,
                block = group.any { it.offScreen && state.offScreen || it.metered && state.metered || it.background && uid !in state.onScreen },
                meter = metered.isNotEmpty(),
                offset = stopping?.let { used(it.packageName) - (rows[it.packageName]?.counted ?: 0) } ?: 0,
                limit = stopping?.limitBytes ?: 0,
            )
        }.sortedBy { it.uid }

    companion object {
        fun encode(apps: List<CoreAppPolicy>, watchNodes: Boolean, watchEpoch: Long): String = buildString {
            append("{\"apps\":[")
            apps.joinTo(this, ",") {
                "{\"uid\":${it.uid},\"block\":${it.block},\"meter\":${it.meter},\"offset\":${it.offset},\"limit\":${it.limit}}"
            }
            append("],\"watch\":").append(watchNodes).append(",\"watchEpoch\":").append(watchEpoch).append('}')
        }
    }
}
