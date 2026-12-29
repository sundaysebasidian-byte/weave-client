package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import android.text.format.DateFormat
import android.os.SystemClock
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.key
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas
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
import io.weave.client.core.diagnostics.TraceReport
import io.weave.client.core.diagnostics.UdpReport
import io.weave.client.data.MeasureServerStore
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.TrafficFormat
import io.weave.client.routing.LocalRouteRuleValidator
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val COMPARE_SAMPLES = 10

// A pasted URL can contain a user name or query that the measurement itself never uses.
@Composable
private fun DiagnosisTarget?.displayTarget(): String = when {
    this == null -> stringResource(R.string.diag_input)
    port == 443 -> host
    ':' in host -> "[$host]:$port"
    else -> "$host:$port"
}

/** Null while the line is still being measured. */
private class Compared(val line: MeasureLine, val report: LatencyReport? = null, val failure: FailureReason? = null)

@Composable
internal fun CompareScreen(source: MeasureSource, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val run = rememberMeasureRun()
    var lines by rememberToolDraft { mutableStateOf(listOf(MeasureLine.DIRECT)) }
    var address by rememberToolDraft { mutableStateOf(MeasureEndpoints.LATENCY_HOST) }
    var rows by rememberToolDraft { mutableStateOf<List<Compared>>(emptyList()) }
    var detail by rememberToolDraft { mutableStateOf<Compared?>(null) }
    val names = rememberLineLabels(lines, nodes)
    // Plain HTTP cannot tell a proxy that answers early from the site itself.
    val target = remember(address) { DiagnosisTarget.parse(address)?.takeIf { it.port != 80 } }
    MeasureToolScreen(
        R.string.mt_compare, run, ready = target != null && lines.isNotEmpty(), onDismiss = onDismiss,
        target = target.displayTarget(),
        parameter = lines.firstOrNull()?.let { names[it] ?: it.label() }?.let { if (lines.size > 1) "$it +${lines.size - 1}" else it }
            ?: stringResource(R.string.mt_pick_node),
        hasResult = rows.any { it.report != null || it.failure != null },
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
            CompareChips(lines, { lines = it; rows = emptyList(); run.clear() }, nodes, !run.running, labels = names)
            MeasureField(address, { address = it; rows = emptyList(); run.clear() }, stringResource(R.string.diag_input),
                target != null, !run.running, "measure-target", go, focusWhenEmpty = true)
        },
    ) {
        val ordered = remember(rows, run.running) {
            rows.filter { run.running || it.report != null || it.failure != null }
                .sortedWith(compareBy(nullsLast(LatencyReport.BEST_FIRST)) { it.report })
        }
        if (ordered.isNotEmpty()) {
            if (!run.running && !run.cancelled && ordered.none { it.report?.medianMs != null }) {
                val why = ordered.first().let { it.failure ?: it.report?.reason ?: FailureReason.OTHER }
                ToolActivity(stringResource(R.string.mt_compare), false, reasonText(why))
            }
            Column(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal)) {
                CompareChart(ordered, names) { detail = it }
            }
        }
        detail?.let { row -> CompareDetails(row, names[row.line] ?: row.line.label()) { detail = null } }
    }
}

@Composable
private fun CompareChart(ordered: List<Compared>, names: Map<MeasureLine, String>, open: (Compared) -> Unit) {
    val axis = remember(ordered) { latencyAxis(ordered.mapNotNull { it.report?.medianMs }) }
    val timed = ordered.any { it.report?.medianMs != null }
    val failures = ordered.any { it.failedSamples > 0 }
    WeaveToolSection(contentPadding = PaddingValues(10.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val nameWidth = maxWidth * 0.27f
            val failureWidth = if (failures) 50.dp else 0.dp
            Column {
                for (row in ordered) key(row.line) {
                    val name = names[row.line] ?: row.line.label()
                    val report = row.report
                    val failure = row.failure ?: report?.takeIf { it.succeeded == 0 }?.let { it.reason ?: FailureReason.OTHER }
                    val reason = failure?.let { reasonText(it) }
                    val description = listOfNotNull(name, reason,
                        report?.medianMs?.let { stringResource(R.string.rpt_median, it.toString()) },
                        report?.jitterMs?.let { stringResource(R.string.mt_jitter) + " " + leftToRight("$it ms") },
                        report?.let { stringResource(R.string.mt_failed) + " ${it.failurePercent}%" },
                    ).joinToString(", ")
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("compare-row")
                        .clickable(enabled = report != null || failure != null) { open(row) }
                        .semantics(mergeDescendants = true) { contentDescription = description },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.width(nameWidth).padding(end = 6.dp), translate = false, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        if (reason != null) Text(reason, Modifier.weight(1f), translate = false,
                            color = weaveToneColor(measureFailureTone(failure)), style = MaterialTheme.typography.bodySmall)
                        else LatencyMark(axis, report, Modifier.weight(1f))
                        if (failures) FailureMarks(row.failedSamples, Modifier.width(failureWidth))
                    }
                }
                if (timed) Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.width(nameWidth))
                    LatencyTicks(axis, Modifier.weight(1f))
                    Spacer(Modifier.width(failureWidth))
                }
            }
        }
    }
}

@Composable
private fun CompareDetails(row: Compared, name: String, dismiss: () -> Unit) {
    DiagnosticSheet(name, dismiss) {
        val report = row.report
        if (report != null) WeaveMetricGrid(listOf(
            WeaveMetric(stringResource(R.string.mt_latency), report.medianMs?.let { "$it ms" } ?: "—"),
            WeaveMetric(stringResource(R.string.mt_jitter), report.jitterMs?.let { "$it ms" } ?: "—"),
            WeaveMetric(stringResource(R.string.mt_failed), "${report.failurePercent}%"),
        ))
        val reasons = when {
            row.failure != null -> listOf(row.failure)
            report == null || report.samples.isEmpty() -> listOf(FailureReason.OTHER)
            else -> report.samples.mapNotNull { it.reason }.distinct()
        }
        reasons.forEach { Text(reasonText(it), color = weaveToneColor(measureFailureTone(it)), translate = false) }
    }
}

private val Compared.failedSamples: Int
    get() = report?.let { it.samples.size - it.succeeded } ?: if (failure != null) 1 else 0

private val SPEED_LIMITS = listOf(10L, 50L, 200L)

/** One direction that did not run is null; the other one still counts. */
private class SpeedOutcome(val report: SpeedReport? = null, val failure: FailureReason? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeedScreen(source: MeasureSource, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val servers = remember(context) { MeasureServerStore(context.applicationContext) }
    val run = rememberMeasureRun()
    var line by rememberToolDraft { mutableStateOf(MeasureLine.RULES) }
    var megabytes by rememberSaveable { mutableStateOf(SPEED_LIMITS.first()) }
    var custom by rememberSaveable { mutableStateOf(servers.customSpeed) }
    var downloadUrl by rememberToolDraft { mutableStateOf(servers[MeasureServerStore.Key.DOWNLOAD]) }
    var uploadUrl by rememberToolDraft { mutableStateOf(servers[MeasureServerStore.Key.UPLOAD]) }
    var download by rememberToolDraft { mutableStateOf<SpeedOutcome?>(null) }
    var upload by rememberToolDraft { mutableStateOf<SpeedOutcome?>(null) }
    var transfer by remember { mutableStateOf<Pair<Boolean, Long>?>(null) }
    fun reset() { download = null; upload = null; run.clear() }
    val from = if (custom) MeasureEndpoints.speedUrl(downloadUrl) else MeasureEndpoints.DOWNLOAD
    val to = if (custom) MeasureEndpoints.speedUrl(uploadUrl) else MeasureEndpoints.UPLOAD
    val valid = (from != null || downloadUrl.isBlank()) && (to != null || uploadUrl.isBlank()) && (from != null || to != null)
    val hosts = listOfNotNull(from, to).mapNotNull { runCatching { java.net.URI(it).host }.getOrNull() }.distinct()
    MeasureToolScreen(
        R.string.plot_speed, run, ready = valid || !custom, onDismiss = onDismiss,
        target = line.label(), parameter = "$megabytes MB", hasResult = !run.running && (download != null || upload != null),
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
                    transfer = up to SystemClock.elapsedRealtime()
                    SpeedOutcome(source.speed(exit, url, up, bytes))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    SpeedOutcome(failure = error.measureReason())
                } finally {
                    transfer = null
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
                            label = { Text("$size MB", translate = false,
                                style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Ltr)) })
                    }
                }
            }
        },
    ) {
        if (download != null || upload != null || transfer != null) {
            SpeedResult(download, upload, transfer, run.running)
        }
    }
}

@Composable
private fun SpeedResult(download: SpeedOutcome?, upload: SpeedOutcome?, transfer: Pair<Boolean, Long>?, running: Boolean) {
    val down = download?.report?.mbps
    val up = upload?.report?.mbps
    val downLabel = stringResource(R.string.mt_down)
    val upLabel = stringResource(R.string.mt_up)
    fun reading(speed: Double) = compactReading(speed, if (speed < 10) 2 else 1)
    val reports = listOfNotNull(download?.report, upload?.report)
    Column(Modifier.fillMaxWidth().testTag("speed-result"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        transfer?.let { TransferTimer(if (it.first) upLabel else downLabel, it.second) }
        val failures = listOfNotNull(
            download?.failure?.let { "$downLabel · " + reasonText(it) },
            upload?.failure?.let { "$upLabel · " + reasonText(it) },
        )
        if (!running && reports.isEmpty() && failures.isNotEmpty()) {
            ToolActivity(stringResource(R.string.plot_speed), false, failures.joinToString(" · "))
        } else if (!running && reports.isNotEmpty()) {
            val values = listOfNotNull(down?.let { "$downLabel ${reading(it)} Mbps" }, up?.let { "$upLabel ${reading(it)} Mbps" })
            val description = stringResource(R.string.tool_summary, stringResource(R.string.plot_speed), values.joinToString(", "))
            val line = remember(down, up) { speedKnots(down, up) }
            val ink = MaterialTheme.colorScheme.onSurface
            Canvas(Modifier.fillMaxWidth().aspectRatio(2f).semantics { contentDescription = description }) {
                inkLine(line, ink)
            }
        }
        if (reports.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.Bottom) {
                for ((label, speed) in listOf(downLabel to down, upLabel to up)) {
                    if (speed == null) continue
                    Column(Modifier.weight(if (label == downLabel) 1.2f else 1f)) {
                        ToolNumber(reading(speed), size = if (speed == reports.maxOf { it.mbps }) 46 else 34)
                        ToolCaption("$label Mbps")
                    }
                }
            }
            if (!running && failures.isNotEmpty()) ToolCaption(failures.joinToString(" · "), Modifier.testTag("measure-failure"))
            val used = reports.fold(0L) { sum, report -> saturatedSum(sum, report.bytes.coerceAtLeast(0)) }
            WeaveToolSection(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal)) {
                StepRow(stringResource(R.string.mt_line), reports.map { exitPath("", it.chain) }.distinct().joinToString(" · "),
                    WeaveStatusTone.NEUTRAL)
                WeaveInsetDivider()
                StepRow(stringResource(R.string.mt_used), leftToRight(TrafficFormat.bytes(used).replace(".0 ", " ")), WeaveStatusTone.NEUTRAL)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UdpScreen(source: MeasureSource, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val servers = remember(context) { MeasureServerStore(context.applicationContext) }
    val run = rememberMeasureRun()
    var line by rememberToolDraft { mutableStateOf(MeasureLine.DIRECT) }
    var custom by rememberSaveable { mutableStateOf(servers.customStun) }
    var address by rememberToolDraft { mutableStateOf(servers[MeasureServerStore.Key.STUN]) }
    var result by rememberToolDraft { mutableStateOf<UdpReport?>(null) }
    fun reset() { result = null; run.clear() }
    val stun = if (custom) listOfNotNull(MeasureEndpoints.stunServer(address)) else MeasureEndpoints.STUN
    val hosts = (stun + MeasureEndpoints.QUIC).map { it.substringBeforeLast(':') }
    MeasureToolScreen(
        R.string.mt_udp, run, ready = stun.isNotEmpty(), onDismiss = onDismiss,
        target = line.label(), parameter = if (custom) stringResource(R.string.mt_own_server) else "STUN",
        hasResult = result != null,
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
    val pass = result.supported && result.udp.state == DiagnosisStep.State.OK
    val verdict = if (result.supported) stepText(result.udp) else stringResource(R.string.mt_udp_off)
    ToolMotifPicture(ToolMotif.PASS, stringResource(R.string.tool_summary, "UDP", verdict), pass)
    WeaveToolSection(modifier = Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal).testTag("udp-result")) {
        StepRow(stringResource(R.string.mt_line), exitPath("", result.chain), WeaveStatusTone.NEUTRAL)
        WeaveInsetDivider()
        if (!result.supported) {
            Reachability("UDP", null, stringResource(R.string.mt_udp_off))
            return@WeaveToolSection
        }
        Reachability("UDP", result.udp)
        WeaveInsetDivider()
        Reachability("QUIC", result.quic)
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
    var line by rememberToolDraft { mutableStateOf(MeasureLine.RULES) }
    var address by rememberToolDraft { mutableStateOf("") }
    var result by rememberToolDraft { mutableStateOf<TlsReport?>(null) }
    val target = remember(address) { DiagnosisTarget.parse(address) }
    fun reset() { result = null; run.clear() }
    MeasureToolScreen(
        R.string.plot_tls, run, ready = target != null, onDismiss = onDismiss, note = stringResource(R.string.mt_tls_note),
        target = target.displayTarget(), parameter = line.label(), hasResult = result != null,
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
                "measure-target", go, focusWhenEmpty = true)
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
    val verdict = if (fine) stringResource(R.string.mt_tls_ok) else messages.joinToString(" · ")
    var details by rememberSaveable(result) { mutableStateOf<Int?>(null) }
    val now = rememberSaveable(result) { System.currentTimeMillis() }
    val chain = stringResource(R.string.plot_chain)
    CertificatePlot(result, now, verdict) { details = it }
    if (details != null) DiagnosticSheet(chain, { details = null }) {
        val selected = certificateGroups(result.certificates.size).getOrNull(details ?: -1)
        if (selected != null) selected.forEach { CertificateSection(result.certificates[it], now) }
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
        if (selected == null) result.certificates.forEach { CertificateSection(it, now) }
    }
}

@Composable
private fun CertificateSection(certificate: CertificateInfo, now: Long) {
    val context = LocalContext.current
    val dates = remember(certificate, context) {
        val format = DateFormat.getMediumDateFormat(context)
        "${format.format(Date(certificate.notBefore))} – ${format.format(Date(certificate.notAfter))}"
    }
    val window = validity(certificate.notBefore, certificate.notAfter, now)
    WeaveToolSection(title = certificate.subject, translateTitle = false, modifier = Modifier.testTag("certificate")) {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StepRow(stringResource(R.string.mt_issued_by), certificate.issuer, WeaveStatusTone.NEUTRAL)
                WeaveInsetDivider()
                StepRow(stringResource(R.string.mt_valid),
                    if (window != null && now in certificate.notBefore..certificate.notAfter)
                        dates + "\n" + stringResource(R.string.mt_days, window.days.toString()) else dates,
                    window?.tone ?: WeaveStatusTone.NEUTRAL)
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
    var node by rememberToolDraft { mutableStateOf<MeasureLine?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var address by rememberToolDraft { mutableStateOf("") }
    var trace by rememberToolDraft { mutableStateOf<TraceReport?>(null) }
    var mtu by rememberToolDraft { mutableStateOf<MtuReport?>(null) }
    val target = remember(address) { DiagnosisTarget.parse(address) }
    fun reset() { trace = null; mtu = null; run.clear() }
    MeasureToolScreen(
        R.string.plot_trace, run, ready = node != null || target != null, onDismiss = onDismiss,
        target = node?.label() ?: target.displayTarget(),
        parameter = when {
            node != null -> stringResource(R.string.mt_node_server)
            target != null && (':' in target.host || LocalRouteRuleValidator.parseIpv4Address(target.host, target.host.length) != null) -> "IP"
            else -> localizedContentDescription("域名")
        },
        hasResult = trace != null,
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
                "measure-target", go, focusWhenEmpty = true)
            if (picking) NodePickerDialog(nodes, setOfNotNull(node), 1, onDismiss = { picking = false }) { picked ->
                picking = false
                node = picked.first()
                reset()
            }
        },
    ) {
        var detail by rememberSaveable(trace) { mutableStateOf<Int?>(null) }
        trace?.let { report -> TracePlot(report, mtu) { detail = it } }
        if (mtu != null || trace != null) {
            Column(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                mtu?.let { MtuResult(it) }
                trace?.let { report -> TraceResult(report) { detail = it } }
                detail?.let { trace?.hops?.getOrNull(it) }?.let { hop -> HopDetails(hop) { detail = null } }
            }
        }
    }
}
