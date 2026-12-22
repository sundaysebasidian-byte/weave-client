package io.weave.client.ui

import android.content.Context
import android.util.AtomicFile
import io.weave.client.core.diagnostics.LocalEvidenceFile
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal data class ResolverTally(val at: Long, val preset: DnsProfile, val transport: DnsTransport, val answers: Int, val tries: Int)

internal object ResolverJournal {
    const val WEEK = 604_800_000L
    const val MAX_RUNS = 12
    const val MAX_BYTES = 16 * 1024
    private val lock = Any()

    fun from(state: DnsProbeState): List<ResolverTally> {
        val at = state.completedAtMs?.takeUnless { state.running } ?: return emptyList()
        return state.results.mapNotNull { (preset, result) ->
            if (preset != result.profile || preset == DnsProfile.CUSTOM || !result.measured ||
                result.attempts !in 1..3 || result.answered !in 0..result.attempts
            ) null else ResolverTally(at, preset, result.transport, result.answered, result.attempts)
        }
    }

    fun retained(rows: List<ResolverTally>, now: Long): List<ResolverTally> =
        rows.asSequence().filter { it.at > 0 && it.at <= now && now - it.at < WEEK &&
            it.preset != DnsProfile.CUSTOM && it.tries in 1..3 && it.answers in 0..it.tries }
            .distinctBy { it.at to it.preset }.sortedByDescending { it.at }.groupBy { it.at }
            .values.take(MAX_RUNS).flatten()

    fun encode(rows: List<ResolverTally>) = rows.joinToString("\n") {
        "${it.at}|${it.preset.name}|${it.transport.name}|${it.answers}|${it.tries}"
    }

    fun decode(text: String): List<ResolverTally> {
        if (text.length > MAX_BYTES) return emptyList()
        return text.lineSequence().mapNotNull { row ->
            val columns = row.split('|', limit = 6)
            if (columns.size != 5) return@mapNotNull null
            val at = columns[0].toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val preset = DnsProfile.entries.firstOrNull { it.name == columns[1] }
                ?.takeUnless { it == DnsProfile.CUSTOM } ?: return@mapNotNull null
            val transport = DnsTransport.entries.firstOrNull { it.name == columns[2] } ?: return@mapNotNull null
            val answers = columns[3].toIntOrNull() ?: return@mapNotNull null
            val tries = columns[4].toIntOrNull() ?: return@mapNotNull null
            // Keep malformed persisted rows out of every caller, not only update(),
            // so a future read path cannot display impossible probe counts.
            if (tries !in 1..3 || answers !in 0..tries) return@mapNotNull null
            ResolverTally(at, preset, transport, answers, tries)
        }.toList()
    }

    suspend fun update(context: Context, append: List<ResolverTally> = emptyList(), clear: Boolean = false): List<ResolverTally> =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val storage = LocalEvidenceFile(AtomicFile(File(context.noBackupFilesDir, "weave-resolver-runs-v1")), MAX_BYTES)
                if (clear) {
                    storage.replace(null)
                    return@synchronized emptyList()
                }
                val previous = storage.read()
                val rows = retained(decode(previous.orEmpty()) + append, System.currentTimeMillis())
                val encoded = encode(rows).ifEmpty { null }
                if (encoded != previous) storage.replace(encoded)
                rows
            }
        }
}
