package io.weave.client.ui

import android.os.SystemClock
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
        fun execute(clear: Boolean) {
            if (busy) return
            val revision = runtime.revision
            busy = true
            status = null
            scope.launch {
                status = try {
                    val result = withContext(Dispatchers.IO) {
                        if (clear) {
                            check(CoreApi(app).flushDnsCache())
                            app.getString(R.string.net_dns_cleared)
                        } else {
                            val started = SystemClock.elapsedRealtime()
                            val answers = PrivateCoreConnections.resolve(app, requireNotNull(host))
                            val elapsed = SystemClock.elapsedRealtime() - started
                            "$elapsed ms\n" + answers.take(8).joinToString("\n") { it.hostAddress.orEmpty() }
                        }
                    }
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
                TextButton(enabled = host != null && !busy, onClick = { execute(false) }) {
                    Text(stringResource(R.string.net_dns_try), translate = false)
                }
                TextButton(enabled = !busy, onClick = { execute(true) }) {
                    Text(stringResource(R.string.net_dns_clear), translate = false)
                }
            }
            if (busy) LinearProgressIndicator()
            status?.let { Text(it, translate = false, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
internal fun ScenarioCheck(subscriptionId: String, name: String, scenario: ManualScenario) {
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    if (!VpnRuntimeState.acceptsEvidence(runtime.revision)) return
    val app = LocalContext.current.applicationContext
    key(subscriptionId, name, scenario, runtime.revision) {
        val scope = rememberCoroutineScope()
        var running by remember { mutableStateOf(false) }
        var report by remember { mutableStateOf<String?>(null) }
        val ai = scenario == ManualScenario.AI
        val services = remember { CommonEndpointProbe.COMMON_ENDPOINTS.filter { it.id == "gpt" || it.id == "claude" } }
        var selected by remember { mutableStateOf(services.first()) }
        if (ai) ChoiceChips(services, selected, { it.label }) { if (!running) { selected = it; report = null } }
        val title = if (ai) stringResource(R.string.net_check_ai, selected.label) else stringResource(R.string.net_check_game)
        TextButton(enabled = !running, onClick = {
            running = true
            report = null
            val revision = runtime.revision
            scope.launch {
                try {
                    val sample = CoreApi(app).checkScenario(mihomoProviderName(subscriptionId),
                        mihomoNodePrefix(subscriptionId) + name, selected.id.takeIf { ai })
                    if (VpnRuntimeState.acceptsEvidence(revision)) {
                        report = when {
                            !ai -> app.getString(if (sample?.udpAdvertised == true) R.string.net_udp_advertised else R.string.net_udp_unknown)
                            sample?.roundTripMs != null -> app.getString(R.string.net_ai_checked, selected.label, sample.roundTripMs)
                            else -> app.getString(R.string.net_ai_failed, selected.label)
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
