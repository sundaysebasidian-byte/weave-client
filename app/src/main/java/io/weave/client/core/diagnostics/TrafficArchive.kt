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

    @Volatile var consentRevision = 0L
        private set

    @Synchronized fun read(today: Long): TrafficHistory = update { TrafficHistoryCodec.retain(it, today) }

    @Synchronized fun configure(days: Int, today: Long, nodes: Boolean? = null): TrafficHistory {
        val result = update { current ->
            require(days == 0 || days in TrafficHistoryCodec.periods)
            if (days == 0) TrafficHistory(null) else {
                val stillAllowed = TrafficHistoryCodec.retain(current, today)
                TrafficHistoryCodec.retain(stillAllowed.copy(consent = TrafficConsent(UUID.randomUUID(), days, nodes ?: (stillAllowed.consent?.nodes == true))), today)
            }
        }
        consentRevision++
        return result
    }

    @Synchronized fun consentAt(today: Long): Pair<Long, TrafficConsent?> = consentRevision to read(today).consent

    @Synchronized fun append(token: UUID, day: Long, today: Long, counts: Map<TrafficKey, TrafficCount>) {
        update { current ->
            val valid = TrafficHistoryCodec.retain(current, today)
            val consent = valid.consent
            if (consent == null || consent.token != token || day !in (today - consent.keepDays + 1)..today) valid else {
                TrafficHistoryCodec.retain(valid.copy(days = mergeTrafficDays(valid.days, day, counts, retainedUnique = true)), today)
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
internal class ForegroundTraffic(
    private val archive: TrafficArchive,
    private val nodes: TrafficNodes? = null,
    private val today: () -> Long = { TrafficArchive.today() },
    private val elapsed: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val counter = TrafficCounter()
    private var initialized = false
    private var allowed: TrafficConsent? = null
    private var day = 0L
    private var lastWrite = 0L
    private var revision = -1L
    private val buffered = mutableMapOf<TrafficKey, TrafficCount>()

    @Synchronized fun accept(snapshot: CoreConnectionsSnapshot) {
        val today = today()
        if (!initialized || today != day || revision != archive.consentRevision) {
            // A consent change revokes the previous token immediately. Its buffered
            // deltas must not become observations under the new permission.
            if (revision != archive.consentRevision) {
                counter.reset()
                buffered.clear()
                allowed = null
                initialized = false
            } else finish()
            val state = archive.consentAt(today)
            revision = state.first
            allowed = state.second
            day = today
            initialized = true
        }
        if (allowed == null) return
        val now = elapsed()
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
        archive.append(token, day, today(), buffered)
        buffered.clear()
    }
}

/** Merge only accepted counts in one map, retaining its original insertion order. */
internal fun mergeTrafficDays(
    days: List<TrafficDay>, day: Long, counts: Map<TrafficKey, TrafficCount>,
    retainedUnique: Boolean = false,
): List<TrafficDay> {
    if (retainedUnique) {
        // The archive caller has already retained distinct (day,key) rows. Index
        // only incoming counters; old history needs neither a Pair nor a map entry.
        val incoming = LinkedHashMap<TrafficKey, TrafficCount>()
        for ((key, count) in counts) {
            if (key.valid() && count.up >= 0 && count.down >= 0 && count.appearances >= 0) incoming[key] = count
        }
        val merged = ArrayList<TrafficDay>(days.size + incoming.size)
        for (row in days) {
            val added = if (row.epochDay == day) incoming.remove(row.key) else null
            // Keep the previous fresh result-row identity and original key/count
            // references even for untouched history.
            merged.add(if (added == null) row.copy() else row.copy(count = row.count + added))
        }
        for ((key, count) in incoming) merged.add(TrafficDay(day, key, TrafficCount() + count))
        return merged
    }
    val merged = days.associateTo(linkedMapOf()) { (epoch, key, bytes) -> (epoch to key) to bytes }
    for ((key, count) in counts) {
        if (!key.valid() || count.up < 0 || count.down < 0 || count.appearances < 0) continue
        val index = day to key
        merged[index] = (merged[index] ?: TrafficCount()) + count
    }
    return merged.map { (k, v) -> TrafficDay(k.first, k.second, v) }
}
