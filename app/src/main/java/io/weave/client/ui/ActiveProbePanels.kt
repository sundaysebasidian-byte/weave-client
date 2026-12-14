package io.weave.client.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.core.diagnostics.CommonEndpointProbe
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.bidirectionalUdpOn
import io.weave.client.core.diagnostics.PrivateCoreConnections
import io.weave.client.core.engine.ManualScenario
import io.weave.client.core.engine.mihomoNodePrefix
import io.weave.client.core.engine.mihomoProviderName
import io.weave.client.core.vpn.VpnRuntimeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ActiveDnsPanel(host: String?) {
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    if (!VpnRuntimeState.acceptsEvidence(runtime.revision)) return
    val app = LocalContext.current.applicationContext
    key(runtime.revision, host) {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf<String?>(null) }
        var watching by remember { mutableStateOf(false) }
        var samples by remember { mutableStateOf(emptyList<Long?>()) }
        var lastAnswers by remember { mutableStateOf<Set<String>?>(null) }
        var changes by remember { mutableIntStateOf(0) }
        val owner = LocalLifecycleOwner.current
        suspend fun lookup(): String {
            val started = SystemClock.elapsedRealtime()
            val answers = withContext(Dispatchers.IO) {
                PrivateCoreConnections.resolve(app, requireNotNull(host)).mapNotNull { it.hostAddress }.toSet()
            }
            val elapsed = SystemClock.elapsedRealtime() - started
            if (!VpnRuntimeState.acceptsEvidence(runtime.revision)) throw CancellationException()
            if (watching) {
                if (lastAnswers != null && answers != lastAnswers) changes++
                lastAnswers = answers
                samples = samples + elapsed
            }
            return "$elapsed ms\n" + answers.take(8).joinToString("\n")
        }
        val failed = stringResource(R.string.net_dns_failed)
        LaunchedEffect(watching) {
            if (!watching) return@LaunchedEffect
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (samples.size < 12 && VpnRuntimeState.acceptsEvidence(runtime.revision)) {
                    status = try {
                        lookup()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        samples = samples + listOf(null)
                        failed
                    }
                    if (samples.size < 12) delay(10_000)
                }
                watching = false
            }
        }
        fun execute(clear: Boolean) {
            if (busy) return
            val revision = runtime.revision
            busy = true
            status = null
            scope.launch {
                status = try {
                    val result = if (clear) {
                        check(CoreApi(app).flushDnsCache())
                        app.getString(R.string.net_dns_cleared)
                    } else lookup()
                    result.takeIf { VpnRuntimeState.acceptsEvidence(revision) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { app.getString(R.string.net_dns_failed) }
                finally { busy = false }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.net_dns_live), translate = false, style = MaterialTheme.typography.labelMedium)
            Row {
                TextButton(enabled = host != null && !busy && !watching, onClick = { execute(false) }) {
                    Text(stringResource(R.string.net_dns_try), translate = false)
                }
                TextButton(enabled = !busy && !watching, onClick = { execute(true) }) {
                    Text(stringResource(R.string.net_dns_clear), translate = false)
                }
            }
            if (host != null) TextButton(enabled = !busy, onClick = {
                if (!watching) {
                    samples = emptyList()
                    changes = 0
                    lastAnswers = null
                    status = null
                }
                watching = !watching
            }) { Text(stringResource(if (watching) R.string.dn_stop else R.string.dns_watch), translate = false) }
            if (samples.isNotEmpty()) {
                val ink = MaterialTheme.colorScheme.primary
                val error = MaterialTheme.colorScheme.error
                val peak = samples.filterNotNull().maxOrNull()?.coerceAtLeast(1) ?: 1L
                Canvas(Modifier.fillMaxWidth().height(38.dp)) {
                    val gap = size.width / 12f
                    samples.forEachIndexed { i, value ->
                        val x = (i + 0.5f) * gap
                        val h = 3.dp.toPx() + (size.height - 6.dp.toPx()) * (value ?: 0L) / peak
                        drawLine(if (value == null) error else ink, Offset(x, center.y - h / 2),
                            Offset(x, center.y + h / 2), 3.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                    }
                }
                val result = samples.filterNotNull().sorted()
                val median = result.getOrNull(result.size / 2)?.let { "$it ms" } ?: "—"
                Text("${result.size}/${samples.size}   p50 $median   " + stringResource(R.string.dns_changes, changes),
                    translate = false, style = MaterialTheme.typography.labelSmall)
            }
            if (busy) LinearProgressIndicator()
            status?.let { Text(it, translate = false, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
internal fun ScenarioCheck(subscriptionId: String, names: List<String>, scenario: ManualScenario) {
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    if (!VpnRuntimeState.acceptsEvidence(runtime.revision)) return
    val app = LocalContext.current.applicationContext
    key(subscriptionId, names, scenario, runtime.revision) {
        val scope = rememberCoroutineScope()
        var running by remember { mutableStateOf(false) }
        var report by remember { mutableStateOf<String?>(null) }
        val ai = scenario == ManualScenario.AI
        val services = remember { CommonEndpointProbe.COMMON_ENDPOINTS.filter { it.id == "gpt" || it.id == "claude" } }
        var selected by remember { mutableStateOf(services.first()) }
        if (ai) ChoiceChips(services, selected, { it.label }) { if (!running) { selected = it; report = null } }
        val title = if (ai) stringResource(R.string.compare_ai, selected.label, names.size)
            else stringResource(R.string.net_check_game)
        TextButton(enabled = !running, onClick = {
            running = true
            report = null
            val revision = runtime.revision
            scope.launch {
                try {
                    val api = CoreApi(app)
                    val provider = mihomoProviderName(subscriptionId)
                    val prefix = mihomoNodePrefix(subscriptionId)
                    if (ai) {
                        val timings = mutableListOf<Pair<String, Long>>()
                        for (name in names.take(3)) {
                            if (!VpnRuntimeState.acceptsEvidence(revision)) return@launch
                            val latency = try {
                                api.checkScenario(provider, prefix + name, selected.id)?.roundTripMs
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) { null }
                            if (latency != null && latency > 0) timings += name to latency
                        }
                        if (VpnRuntimeState.acceptsEvidence(revision)) {
                            val best = timings.minByOrNull { it.second }
                            report = if (best == null) app.getString(R.string.net_ai_failed, selected.label) else {
                                val ranking = timings.sortedBy { it.second }.joinToString("\n") { "${it.first} · ${it.second} ms" }
                                ranking + "\n" + app.getString(R.string.net_ai_checked, selected.label, best.second)
                            }
                        }
                    } else {
                        val terminal = prefix + names.first()
                        val declared = api.checkScenario(provider, terminal, null)?.udpAdvertised == true
                        val observed = api.connections().connections.count { it.bidirectionalUdpOn(terminal) }
                        if (VpnRuntimeState.acceptsEvidence(revision)) {
                            report = if (observed > 0) app.getString(R.string.udp_observed, observed)
                            else app.getString(if (declared) R.string.net_udp_advertised else R.string.net_udp_unknown)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { report = app.getString(R.string.net_dns_failed) }
                finally { running = false }
            }
        }) { Text(title, translate = false) }
        if (running) LinearProgressIndicator()
        report?.let { Text(it, style = MaterialTheme.typography.bodySmall, translate = false) }
    }
}
