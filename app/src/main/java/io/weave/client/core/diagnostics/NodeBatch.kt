package io.weave.client.core.diagnostics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal val entrySites = CommonEndpointProbe.COMMON_ENDPOINTS.filter { it.kind == CommonEndpointKind.UNLOCK_ENTRY }

internal fun downloadShares(limit: Long, count: Int): List<Long> {
    require(count in 1..5 && limit in count.toLong()..200_000_000L)
    // Reserve the whole share even on timeout. Partial downloads cannot be reclaimed safely.
    return List(count) { index -> limit / count + if (index < limit % count) 1 else 0 }
}

internal suspend fun compareEntries(
    lines: List<MeasureLine>,
    probe: suspend (MeasureLine, String) -> Long?,
    publish: (MeasureLine, String, Long?) -> Unit,
) = coroutineScope {
    require(lines.size in 1..5 && lines.all { it.kind == MeasureLine.Kind.NODE })
    val gate = Semaphore(3)
    lines.forEach { line ->
        launch {
            gate.withPermit {
                for (site in entrySites) {
                    currentCoroutineContext().ensureActive()
                    val elapsed = try {
                        probe(line, site.id)?.takeIf { it > 0 }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    currentCoroutineContext().ensureActive()
                    publish(line, site.id, elapsed)
                }
            }
        }
    }
}
