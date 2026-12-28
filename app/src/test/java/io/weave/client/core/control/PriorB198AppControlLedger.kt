package io.weave.client.core.control

import java.time.LocalDate

internal class PriorB198AppControlLedger(saved: Map<String, SavedUsage> = emptyMap()) {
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
        for ((app, uid) in apps) {
            if (app.limitBytes <= 0L) continue
            val period = app.period.key(today)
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
            apps.joinTo(this, ",") {
                "{\"uid\":${it.uid},\"block\":${it.block},\"meter\":${it.meter},\"offset\":${it.offset},\"limit\":${it.limit}}"
            }
            append("],\"watch\":").append(watchNodes).append(",\"watchEpoch\":").append(watchEpoch).append('}')
        }
    }
}
