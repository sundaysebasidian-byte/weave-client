package io.weave.client.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R
import io.weave.client.core.diagnostics.CertificateInfo
import io.weave.client.core.diagnostics.DiagnosisStep
import io.weave.client.core.diagnostics.DiagnosisTarget
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.core.diagnostics.LatencyReport
import io.weave.client.core.diagnostics.MeasureEndpoints
import io.weave.client.core.diagnostics.MeasureLine
import io.weave.client.core.diagnostics.MtuReport
import io.weave.client.core.diagnostics.SpeedReport
import io.weave.client.core.diagnostics.TlsReport
import io.weave.client.core.diagnostics.TraceHop
import io.weave.client.core.diagnostics.TraceReport
import io.weave.client.core.diagnostics.UdpReport
import io.weave.client.data.MeasureServerStore
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.TrafficFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val COMPARE_SAMPLES = 10

/** Null while the line is still being measured. */
private class Compared(val line: MeasureLine, val report: LatencyReport? = null, val failure: FailureReason? = null)

@Composable
internal fun CompareScreen(source: MeasureSource, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val run = rememberMeasureRun()
    var lines by remember { mutableStateOf(listOf(MeasureLine.DIRECT)) }
    var address by remember { mutableStateOf(MeasureEndpoints.LATENCY_HOST) }
    var rows by remember { mutableStateOf<List<Compared>>(emptyList()) }
    // Plain HTTP cannot tell a proxy that answers early from the site itself.
    val target = remember(address) { DiagnosisTarget.parse(address)?.takeIf { it.port != 80 } }
    MeasureToolScreen(
        R.string.mt_compare, run, ready = target != null && lines.isNotEmpty(), onDismiss = onDismiss,
        note = stringResource(R.string.mt_compare_note, COMPARE_SAMPLES.toString()),
        onStart = {
            val chosen = lines
            val site = checkNotNull(target)
            rows = chosen.map { Compared(it) }
            run.start {
                source.load(chosen)
                chosen.forEach { line ->
                    launch {
                        val done = try {
                            Compared(line, source.latency(line, site, COMPARE_SAMPLES))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Compared(line, failure = error.measureReason())
                        }
                        rows = rows.map { if (it.line == line) done else it }
                    }
                }
            }
        },
        inputs = { go ->
            CompareChips(lines, { lines = it; rows = emptyList() }, nodes, !run.running)
            MeasureField(address, { address = it; rows = emptyList() }, stringResource(R.string.diag_input), target != null, !run.running,
                "measure-target", go)
        },
    ) {
        val ordered = remember(rows) {
            rows.sortedWith(compareBy(nullsLast(LatencyReport.BEST_FIRST)) { it.report })
        }
        ordered.forEach { row ->
            if (row.report == null && row.failure == null && !run.running) return@forEach
            CompareRow(row)
        }
    }
}

@Composable
private fun CompareRow(row: Compared) {
    val report = row.report
    val failure = row.failure ?: report?.reason?.takeIf { report.succeeded == 0 }
    WeaveToolSection(title = row.line.label(), translateTitle = false, modifier = Modifier.testTag("compare-row"),
        trailing = report?.let { { WeaveSampleMeter(it.succeeded, it.samples.size) } }) {
        if (failure != null) {
            Text(reasonText(failure), color = weaveToneColor(WeaveStatusTone.CRITICAL), fontSize = 13.sp, translate = false)
            return@WeaveToolSection
        }
        WeaveMetricGrid(listOf(
            WeaveMetric(stringResource(R.string.mt_latency), millis(report?.medianMs)),
            WeaveMetric(stringResource(R.string.mt_jitter), millis(report?.jitterMs)),
            WeaveMetric(stringResource(R.string.mt_failed), report?.let { "${it.failurePercent}%" } ?: "—",
                if ((report?.failurePercent ?: 0) > 0) WeaveStatusTone.CAUTION else WeaveStatusTone.NEUTRAL),
        ))
        report?.reason?.let {
            Text(reasonText(it), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, translate = false)
        }
    }
}

private fun millis(value: Long?): String = value?.let(::elapsedText) ?: "—"

private val SPEED_LIMITS = listOf(10L, 50L, 200L)

/** One direction that did not run is null; the other one still counts. */
private class SpeedOutcome(val report: SpeedReport? = null, val failure: FailureReason? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeedScreen(source: MeasureSource, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val servers = remember(context) { MeasureServerStore(context.applicationContext) }
    val run = rememberMeasureRun()
    var line by remember { mutableStateOf(MeasureLine.RULES) }
    var megabytes by remember { mutableStateOf(SPEED_LIMITS.first()) }
    var custom by remember { mutableStateOf(servers.customSpeed) }
    var downloadUrl by remember { mutableStateOf(servers[MeasureServerStore.Key.DOWNLOAD]) }
    var uploadUrl by remember { mutableStateOf(servers[MeasureServerStore.Key.UPLOAD]) }
    var download by remember { mutableStateOf<SpeedOutcome?>(null) }
    var upload by remember { mutableStateOf<SpeedOutcome?>(null) }
    fun reset() { download = null; upload = null; run.clear() }
    val from = if (custom) MeasureEndpoints.speedUrl(downloadUrl) else MeasureEndpoints.DOWNLOAD
    val to = if (custom) MeasureEndpoints.speedUrl(uploadUrl) else MeasureEndpoints.UPLOAD
    val valid = (from != null || downloadUrl.isBlank()) && (to != null || uploadUrl.isBlank()) && (from != null || to != null)
    val hosts = listOfNotNull(from, to).mapNotNull { runCatching { java.net.URI(it).host }.getOrNull() }.distinct()
    MeasureToolScreen(
        R.string.mt_speed, run, ready = valid || !custom, onDismiss = onDismiss,
        note = if (hosts.isEmpty()) "" else stringResource(R.string.mt_contacts, hosts.joinToString()),
        onStart = {
            reset()
            servers.customSpeed = custom
            if (custom) {
                servers[MeasureServerStore.Key.DOWNLOAD] = downloadUrl.trim()
                servers[MeasureServerStore.Key.UPLOAD] = uploadUrl.trim()
            }
            val exit = line
            val bytes = megabytes * 1_000_000
            run.start {
                suspend fun measure(url: String, up: Boolean) = try {
                    SpeedOutcome(source.speed(exit, url, up, bytes))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    SpeedOutcome(failure = error.measureReason())
                }
                source.load(listOf(exit))
                if (from != null) download = measure(from, false)
                if (to != null) upload = measure(to, true)
            }
        },
        inputs = { go ->
            LineChips(line, { line = it; reset() }, nodes, !run.running)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!custom, { custom = false; reset() }, enabled = !run.running, label = { Text("Cloudflare", translate = false) })
                FilterChip(custom, { custom = true; reset() }, enabled = !run.running, modifier = Modifier.testTag("speed-custom"),
                    label = { Text(stringResource(R.string.mt_own_server), translate = false) })
            }
            if (custom) {
                MeasureField(downloadUrl, { downloadUrl = it; reset() }, stringResource(R.string.mt_down_url), from != null, !run.running,
                    "speed-download-url", go)
                MeasureField(uploadUrl, { uploadUrl = it; reset() }, stringResource(R.string.mt_up_url), to != null, !run.running,
                    "speed-upload-url", go)
            }
            Column {
                Text(stringResource(R.string.mt_limit), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SPEED_LIMITS.forEach { size ->
                        FilterChip(megabytes == size, { megabytes = size; reset() }, enabled = !run.running,
                            label = { Text("$size MB", translate = false) })
                    }
                }
            }
        },
    ) {
        if (download != null || upload != null) WeaveToolSection(modifier = Modifier.testTag("speed-result")) {
            WeaveMetricGrid(listOfNotNull(
                download?.let { WeaveMetric(stringResource(R.string.mt_down), it.text()) },
                upload?.let { WeaveMetric(stringResource(R.string.mt_up), it.text()) },
            ), columns = 2)
            val reports = listOfNotNull(download?.report, upload?.report)
            listOfNotNull(download?.failure, upload?.failure).distinct().forEach {
                Text(reasonText(it), color = weaveToneColor(WeaveStatusTone.CRITICAL), fontSize = 13.sp, translate = false)
            }
            if (reports.isNotEmpty()) {
                StepRow(stringResource(R.string.mt_line), exitPath("", reports.first().chain), WeaveStatusTone.NEUTRAL)
                WeaveInsetDivider()
                StepRow(stringResource(R.string.mt_used), TrafficFormat.bytes(reports.sumOf { it.bytes }), WeaveStatusTone.NEUTRAL)
            }
        }
    }
}

private fun SpeedOutcome.text(): String =
    report?.let { String.format(Locale.ROOT, if (it.mbps < 10) "%.2f Mbps" else "%.1f Mbps", it.mbps) } ?: "—"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UdpScreen(source: MeasureSource, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val servers = remember(context) { MeasureServerStore(context.applicationContext) }
    val run = rememberMeasureRun()
    var line by remember { mutableStateOf(MeasureLine.DIRECT) }
    var custom by remember { mutableStateOf(servers.customStun) }
    var address by remember { mutableStateOf(servers[MeasureServerStore.Key.STUN]) }
    var result by remember { mutableStateOf<UdpReport?>(null) }
    fun reset() { result = null; run.clear() }
    val stun = if (custom) listOfNotNull(MeasureEndpoints.stunServer(address)) else MeasureEndpoints.STUN
    val hosts = (stun + MeasureEndpoints.QUIC).map { it.substringBeforeLast(':') }
    MeasureToolScreen(
        R.string.mt_udp, run, ready = stun.isNotEmpty(), onDismiss = onDismiss,
        note = stringResource(R.string.mt_contacts, hosts.joinToString()),
        onStart = {
            reset()
            servers.customStun = custom
            if (custom) servers[MeasureServerStore.Key.STUN] = address.trim()
            val exit = line
            run.start {
                source.load(listOf(exit))
                result = source.udp(exit, stun, MeasureEndpoints.QUIC)
            }
        },
        inputs = { go ->
            LineChips(line, { line = it; reset() }, nodes, !run.running)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!custom, { custom = false; reset() }, enabled = !run.running,
                    label = { Text("Cloudflare + Google", translate = false) })
                FilterChip(custom, { custom = true; reset() }, enabled = !run.running, modifier = Modifier.testTag("stun-custom"),
                    label = { Text(stringResource(R.string.mt_own_server), translate = false) })
            }
            if (custom) MeasureField(address, { address = it; reset() }, stringResource(R.string.mt_stun), stun.isNotEmpty(), !run.running,
                "stun-address", go)
        },
    ) {
        result?.let { UdpResult(it) }
    }
}

@Composable
private fun UdpResult(result: UdpReport) {
    WeaveToolSection(modifier = Modifier.testTag("udp-result")) {
        StepRow(stringResource(R.string.mt_line), exitPath("", result.chain), WeaveStatusTone.NEUTRAL)
        WeaveInsetDivider()
        if (!result.supported) {
            StepRow("UDP", stringResource(R.string.mt_udp_off), WeaveStatusTone.CAUTION)
            return@WeaveToolSection
        }
        StepRow("UDP", stepText(result.udp), stepTone(result.udp))
        WeaveInsetDivider()
        StepRow("QUIC", stepText(result.quic), stepTone(result.quic))
        if (result.udp.state != DiagnosisStep.State.OK) return@WeaveToolSection
        WeaveInsetDivider()
        StepRow(stringResource(R.string.mt_nat), stringResource(when (result.nat) {
            UdpReport.Nat.NONE -> R.string.mt_nat_none
            UdpReport.Nat.FULL -> R.string.mt_nat_full
            UdpReport.Nat.ADDRESS -> R.string.mt_nat_address
            UdpReport.Nat.PORT -> R.string.mt_nat_port
            UdpReport.Nat.CONE -> R.string.mt_nat_cone
            UdpReport.Nat.SYMMETRIC -> R.string.mt_nat_symmetric
            UdpReport.Nat.UNKNOWN -> R.string.mt_nat_unknown
        }), WeaveStatusTone.NEUTRAL)
        WeaveInsetDivider()
        StepRow(stringResource(R.string.mt_public), result.address, WeaveStatusTone.NEUTRAL)
    }
}

@Composable
internal fun TlsScreen(source: MeasureSource, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val run = rememberMeasureRun()
    var line by remember { mutableStateOf(MeasureLine.RULES) }
    var address by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<TlsReport?>(null) }
    val target = remember(address) { DiagnosisTarget.parse(address) }
    fun reset() { result = null; run.clear() }
    MeasureToolScreen(
        R.string.mt_tls, run, ready = target != null, onDismiss = onDismiss, note = stringResource(R.string.mt_tls_note),
        onStart = {
            reset()
            val exit = line
            val site = checkNotNull(target)
            run.start {
                source.load(listOf(exit))
                result = source.tls(exit, site)
            }
        },
        inputs = { go ->
            MeasureField(address, { address = it; reset() }, stringResource(R.string.diag_input), target != null, !run.running,
                "measure-target", go)
            LineChips(line, { line = it; reset() }, nodes, !run.running)
        },
    ) {
        result?.let { TlsResult(it) }
    }
}

@Composable
private fun TlsResult(result: TlsReport) {
    val fine = result.problems.isEmpty()
    val messages = result.problems.map { problem ->
        stringResource(when (problem) {
            TlsReport.Problem.EXPIRED -> R.string.mt_tls_expired
            TlsReport.Problem.EARLY -> R.string.mt_tls_early
            TlsReport.Problem.NAME -> R.string.mt_tls_name
            TlsReport.Problem.ISSUER -> R.string.mt_tls_issuer
            TlsReport.Problem.OTHER -> R.string.rec_certificate
        })
    }
    WeaveNotice(
        icon = if (fine) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
        message = if (fine) stringResource(R.string.mt_tls_ok) else messages.joinToString("\n"),
        tone = if (fine) WeaveStatusTone.POSITIVE else WeaveStatusTone.CRITICAL, translateMessage = false,
        modifier = Modifier.testTag("tls-verdict").semantics { liveRegion = LiveRegionMode.Polite },
    )
    WeaveToolSection {
        StepRow(stringResource(R.string.mt_line), exitPath("", result.chain), WeaveStatusTone.NEUTRAL)
        WeaveInsetDivider()
        StepRow(stringResource(R.string.mt_protocol), listOf(result.version, result.alpn).filter { it.isNotEmpty() }.joinToString(" · "),
            if (result.version == "TLS 1.0" || result.version == "TLS 1.1") WeaveStatusTone.CAUTION else WeaveStatusTone.NEUTRAL)
        WeaveInsetDivider()
        StepRow(stringResource(R.string.mt_cipher), result.cipher, WeaveStatusTone.NEUTRAL)
        if (result.root.isNotEmpty()) {
            WeaveInsetDivider()
            StepRow(stringResource(R.string.mt_root), result.root, WeaveStatusTone.NEUTRAL)
        }
    }
    result.certificates.forEach { CertificateSection(it) }
}

@Composable
private fun CertificateSection(certificate: CertificateInfo) {
    val context = LocalContext.current
    val now = remember(certificate) { System.currentTimeMillis() }
    val dates = remember(certificate, context) {
        val format = DateFormat.getMediumDateFormat(context)
        "${format.format(Date(certificate.notBefore))} – ${format.format(Date(certificate.notAfter))}"
    }
    val days = (certificate.notAfter - now) / 86_400_000
    val current = now in certificate.notBefore..certificate.notAfter
    WeaveToolSection(title = certificate.subject, translateTitle = false, modifier = Modifier.testTag("certificate")) {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StepRow(stringResource(R.string.mt_issued_by), certificate.issuer, WeaveStatusTone.NEUTRAL)
                WeaveInsetDivider()
                StepRow(stringResource(R.string.mt_valid),
                    if (current) dates + "\n" + stringResource(R.string.mt_days, days.toString()) else dates,
                    if (!current) WeaveStatusTone.CRITICAL else if (days < 14) WeaveStatusTone.CAUTION else WeaveStatusTone.NEUTRAL)
                if (certificate.names.isNotEmpty()) {
                    WeaveInsetDivider()
                    val more = certificate.nameCount - certificate.names.size
                    StepRow(stringResource(R.string.mt_names), certificate.names.joinToString("\n") + if (more > 0) "\n+$more" else "",
                        WeaveStatusTone.NEUTRAL)
                }
                WeaveInsetDivider()
                StepRow(stringResource(R.string.mt_key), certificate.key, WeaveStatusTone.NEUTRAL)
                WeaveInsetDivider()
                StepRow(stringResource(R.string.mt_signature), certificate.signature, WeaveStatusTone.NEUTRAL)
                WeaveInsetDivider()
                StepRow("SHA-256", certificate.sha256.chunked(4).joinToString(" "), WeaveStatusTone.NEUTRAL)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PathScreen(source: MeasureSource, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val run = rememberMeasureRun()
    var node by remember { mutableStateOf<MeasureLine?>(null) }
    var picking by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var trace by remember { mutableStateOf<TraceReport?>(null) }
    var mtu by remember { mutableStateOf<MtuReport?>(null) }
    val target = remember(address) { DiagnosisTarget.parse(address) }
    fun reset() { trace = null; mtu = null; run.clear() }
    MeasureToolScreen(
        R.string.mt_path, run, ready = node != null || target != null, onDismiss = onDismiss, note = stringResource(R.string.mt_path_note),
        onStart = {
            reset()
            val server = node
            val host = target?.host.orEmpty()
            run.start {
                source.load(listOfNotNull(server))
                trace = source.trace(server, host)
                mtu = source.mtu(server, host)
            }
        },
        inputs = { go ->
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(node == null, { node = null; reset() }, enabled = !run.running,
                    label = { Text(stringResource(R.string.diag_input), translate = false) })
                FilterChip(node != null, { picking = true }, enabled = !run.running && nodes.isNotEmpty(), modifier = Modifier.testTag("line-node"),
                    label = {
                        Text(stringResource(R.string.mt_node_server) + (node?.let { " · " + it.label() } ?: ""), translate = false, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    })
            }
            if (node == null) MeasureField(address, { address = it; reset() }, stringResource(R.string.diag_input), target != null, !run.running,
                "measure-target", go)
        },
    ) {
        mtu?.let { MtuResult(it) }
        trace?.let { TraceResult(it) }
    }
    if (picking) NodePickerDialog(nodes, setOfNotNull(node), 1, onDismiss = { picking = false }) { picked ->
        picking = false
        node = picked.first()
        reset()
    }
}

@Composable
private fun MtuResult(result: MtuReport) {
    WeaveToolSection(modifier = Modifier.testTag("mtu-result")) {
        StepRow(stringResource(R.string.mt_mtu_path), result.pathMtu?.toString() ?: stringResource(R.string.mt_mtu_unknown),
            when {
                result.pathMtu == null -> WeaveStatusTone.CAUTION
                result.atLinkLimit -> WeaveStatusTone.POSITIVE
                else -> WeaveStatusTone.NEUTRAL
            })
        if (result.linkMtu > 0) {
            WeaveInsetDivider()
            StepRow(stringResource(R.string.mt_mtu_link), result.linkMtu.toString(), WeaveStatusTone.NEUTRAL)
        }
    }
}

@Composable
private fun TraceResult(result: TraceReport) {
    WeaveToolSection(title = result.address, translateTitle = false, modifier = Modifier.testTag("trace-result")) {
        result.hops.forEachIndexed { index, hop ->
            if (index > 0) WeaveInsetDivider()
            HopRow(hop)
        }
        if (!result.reached) Text(stringResource(R.string.mt_unreached), color = weaveToneColor(WeaveStatusTone.CAUTION),
            fontSize = 13.sp, lineHeight = 19.sp, translate = false)
    }
}

@Composable
private fun HopRow(hop: TraceHop) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(hop.ttl.toString(), color = muted, fontSize = 13.sp, modifier = Modifier.widthIn(min = 22.dp), translate = false,
            style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers))
        Text(hop.address.ifEmpty { stringResource(R.string.mt_silent) }, fontSize = 14.sp, modifier = Modifier.weight(1f), translate = false,
            fontWeight = if (hop.address.isEmpty()) FontWeight.Normal else FontWeight.Medium,
            color = if (hop.address.isEmpty()) muted else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content))
        hop.bestMs?.let {
            val time = String.format(Locale.ROOT, if (it < 10) "%.1f ms" else "%.0f ms", it)
            Text(if (hop.lost > 0) "$time · ${hop.timesMs.size}/${hop.sent}" else time, color = muted, fontSize = 13.sp, translate = false,
                style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers))
        }
    }
}
