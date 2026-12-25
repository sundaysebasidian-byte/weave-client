package io.weave.client.core.diagnostics

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import java.time.LocalDate
import java.util.UUID

/** Process-local serialization. No scheduler, backup or account involvement. */
internal class TrafficArchive(file: File) {
    private val storage = LocalEvidenceFile(AtomicFile(file), TrafficHistoryCodec.BYTE_CAP)

    @Synchronized fun read(today: Long): TrafficHistory = update { TrafficHistoryCodec.retain(it, today) }

    @Synchronized fun configure(days: Int, today: Long, nodes: Boolean? = null): TrafficHistory = update { current ->
        require(days == 0 || days in TrafficHistoryCodec.periods)
        if (days == 0) TrafficHistory(null) else {
            val stillAllowed = TrafficHistoryCodec.retain(current, today)
            TrafficHistoryCodec.retain(stillAllowed.copy(consent = TrafficConsent(UUID.randomUUID(), days, nodes ?: (stillAllowed.consent?.nodes == true))), today)
        }
    }

    @Synchronized fun append(token: UUID, day: Long, today: Long, counts: Map<TrafficKey, TrafficCount>) {
        update { current ->
            val valid = TrafficHistoryCodec.retain(current, today)
            val consent = valid.consent
            if (consent == null || consent.token != token || day !in (today - consent.keepDays + 1)..today) valid else {
                val merged = valid.days.associate { (epoch, key, bytes) -> (epoch to key) to bytes }.toMutableMap()
                counts.filter { (k, v) -> k.valid() && v.up >= 0 && v.down >= 0 && v.appearances >= 0 }.forEach { (key, count) ->
                    val index = day to key
                    merged[index] = (merged[index] ?: TrafficCount()) + count
                }
                TrafficHistoryCodec.retain(valid.copy(days = merged.map { (k, v) -> TrafficDay(k.first, k.second, v) }), today)
            }
        }
    }

    private inline fun update(action: (TrafficHistory) -> TrafficHistory): TrafficHistory {
        val raw = storage.read()
        val result = action(TrafficHistoryCodec.decode(raw.orEmpty()))
        val encoded = TrafficHistoryCodec.encode(result)
        if (encoded != raw) storage.replace(encoded)
        return result
    }

    companion object {
        private var singleton: TrafficArchive? = null
        @Synchronized fun of(context: Context): TrafficArchive = singleton ?: TrafficArchive(
            File(context.applicationContext.noBackupFilesDir, "weave-foreground-traffic-v1"),
        ).also { singleton = it }
        fun today(): Long = LocalDate.now().toEpochDay()
    }
}

/** Exit identity comes from the terminal in chains, independently of socket ownership. */
internal fun CoreConnection.trafficCounter(nodes: TrafficNodes?): ObservedCounter? {
    if (!hasMeasuredCounters || startedAtInstant == null) return null
    return ObservedCounter(
        id, startedAt, evidenceRoute(observedTerminal), evidenceRule(observedRule), uploadBytes, downloadBytes, nodes?.key(this),
    )
}

/** Accepts data from the existing foreground reader; never polls a second time. */
internal class ForegroundTraffic(private val archive: TrafficArchive, private val nodes: TrafficNodes? = null) {
    private val counter = TrafficCounter()
    private var initialized = false
    private var allowed: TrafficConsent? = null
    private var day = 0L
    private var lastWrite = 0L
    private val buffered = mutableMapOf<TrafficKey, TrafficCount>()

    @Synchronized fun accept(snapshot: CoreConnectionsSnapshot) {
        val today = TrafficArchive.today()
        if (!initialized || today != day) {
            finish()
            allowed = archive.read(today).consent
            day = today
            initialized = true
        }
        if (allowed == null) return
        val now = SystemClock.elapsedRealtime()
        val catalog = nodes.takeIf { allowed?.nodes == true }
        val rows = snapshot.connections.asSequence().mapNotNull { it.trafficCounter(catalog) }
        for ((key, bytes) in counter.sample(rows.asIterable(), now)) buffered[key] = (buffered[key] ?: TrafficCount()) + bytes
        if (now - lastWrite >= 15_000) { flush(); lastWrite = now }
    }

    @Synchronized fun finish() {
        try { flush() } finally {
            counter.reset()
            initialized = false
            allowed = null
            buffered.clear()
        }
    }

    private fun flush() {
        val token = allowed?.token ?: return
        if (buffered.isEmpty()) return
        archive.append(token, day, TrafficArchive.today(), buffered)
        buffered.clear()
    }
}
