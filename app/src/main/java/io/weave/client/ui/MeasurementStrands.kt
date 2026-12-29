package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R
import io.weave.client.core.diagnostics.MtuReport
import io.weave.client.core.diagnostics.TlsReport
import io.weave.client.core.diagnostics.TraceHop
import io.weave.client.core.diagnostics.TraceReport

@Composable
internal fun TracePlot(report: TraceReport, mtu: MtuReport?, open: (Int) -> Unit) {
    val hops = report.hops
    val last = hops.lastOrNull()?.bestMs?.takeIf { report.reached && it.isFinite() && it >= 0 }
    val reading = last?.let { compactReading(it, 1) + " ms" }
    val summary = listOfNotNull(
        if (hops.isNotEmpty()) stringResource(R.string.tool_hops, hops.size.toString()) else null,
        mtu?.pathMtu?.takeIf { it > 0 }?.let { leftToRight("MTU $it") },
    ).joinToString(" · ")
    val description = stringResource(R.string.tool_summary, stringResource(R.string.plot_trace),
        listOf(summary, reading ?: stringResource(R.string.mt_unreached)).joinToString(", "))
    val scheme = MaterialTheme.colorScheme
    if (hops.isEmpty()) LooseStrands(description)
    else BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(360f / 272f)) {
        val unit = maxWidth / 360
        val font = LocalDensity.current.fontScale
        val width = maxOf(48.dp, 40.dp * font)
        val marks = remember(hops, maxWidth, width) { hopMarks(hops.map { it.bestMs }, maxWidth.value, width.value) }
        val line = remember(marks) { hopStrand(marks) }
        Canvas(Modifier.matchParentSize().semantics { contentDescription = description }) {
            if (line != null) inkLine(line, scheme.onSurface)
            for (mark in marks) {
                val center = toolPoint(mark.x, mark.y)
                if (mark.delay != null) drawCircle(scheme.onSurface, 6.dp.toPx(), center)
                else {
                    drawCircle(scheme.background, 5.dp.toPx(), center)
                    drawCircle(scheme.onSurfaceVariant, 5.dp.toPx(), center, style = Stroke(2.dp.toPx()))
                }
            }
        }
        for (mark in marks) {
            val hop = hops[mark.index]
            val label = mark.delay?.let { compactReading(it, if (it < 10) 1 else 0) }
            val time = label?.let { "$it ms" } ?: stringResource(R.string.mt_silent)
            val name = stringResource(R.string.tool_hop, hop.ttl.toString(), time, hop.lost.toString(), hop.sent.toString())
            // Relative offsets mirror the targets along with the ink, without mirroring the digits.
            val left = (unit * mark.x - width / 2).coerceIn(0.dp, (maxWidth - width).coerceAtLeast(0.dp))
            Box(Modifier.offset(x = left, y = unit * mark.y - 24.dp).size(width, 48.dp)
                .testTag("hop-${hop.ttl}").clickable(role = Role.Button) { open(mark.index) }
                .semantics { contentDescription = name })
            if (label != null) PlotLabel(label, Modifier.offset(x = left, y = unit * mark.y - 34.dp)
                .size(width, 24.dp), true)
            PlotLabel(hop.ttl.toString(), Modifier.offset(x = left, y = unit * 240).size(width, 24.dp), false)
        }
    }
    Column {
        if (reading != null) ToolNumber(reading)
        if (summary.isNotBlank()) ToolCaption(summary)
    }
}

@Composable
internal fun HopDetails(hop: TraceHop, dismiss: () -> Unit) {
    DiagnosticSheet(hop.address.ifBlank { stringResource(R.string.mt_silent) }, dismiss) {
        val times = hop.timesMs.filter { it.isFinite() && it >= 0 }.joinToString(", ") { compactReading(it, 1) + " ms" }
        Text(stringResource(R.string.tool_hop, hop.ttl.toString(), times.ifEmpty { stringResource(R.string.mt_silent) },
            hop.lost.toString(), hop.sent.toString()), translate = false, modifier = Modifier.testTag("hop-details"))
    }
}

@Composable
private fun PlotLabel(value: String, modifier: Modifier, strong: Boolean) {
    androidx.compose.material3.Text(value, modifier, maxLines = 1, textAlign = TextAlign.Center,
        color = if (strong) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Ltr),
        fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
        autoSize = TextAutoSize.StepBased(8.sp, if (strong) 13.sp else 12.sp, 1.sp))
}

@Composable
internal fun CertificatePlot(report: TlsReport, now: Long, verdict: String, open: (Int) -> Unit) {
    val certs = report.certificates
    val groups = remember(certs) { certificateGroups(certs.size) }
    val title = stringResource(R.string.plot_chain)
    val validity = remember(certs, now) { certs.map { validity(it.notBefore, it.notAfter, now) } }
    val scheme = MaterialTheme.colorScheme
    val good = weaveToneColor(WeaveStatusTone.POSITIVE)
    val description = stringResource(R.string.tool_summary, title, verdict)
    if (groups.isEmpty()) LooseStrands(description)
    else BoxWithConstraints(Modifier.fillMaxWidth()) {
        val radius = if (groups.size == 4) 46f else 58f
        val spacing = if (groups.size == 4) 72f else 88f
        val unit = maxWidth / 360
        val centers = groups.indices.map { 180 + (it - groups.lastIndex * .5f) * spacing }
        val windows = groups.map { group -> group.map { validity[it] } }
        val broken = groups.mapIndexed { index, group ->
            windows[index].any { it == null || it.tone == WeaveStatusTone.CRITICAL } ||
                (group.first == 0 && report.problems.any { it != TlsReport.Problem.ISSUER }) ||
                (group.last == certs.lastIndex && TlsReport.Problem.ISSUER in report.problems)
        }
        val rings = remember(centers, broken) {
            centers.mapIndexed { i, x -> certificateRing(x, radius, broken[i]) }
        }
        Canvas(Modifier.fillMaxWidth().aspectRatio(360f / 175f).semantics { contentDescription = description }) {
            for ((i, ring) in rings.withIndex()) {
                // Break the lower crossing of the right-hand ring to show the left one passing over it.
                val crossing = if (broken[i]) 125 else 107
                val gap = if (i == 0) IntRange.EMPTY else (crossing - 3)..(crossing + 3)
                val fraction = windows[i].minOf { it?.fraction ?: 0f }
                val ink = when {
                    broken[i] -> scheme.error
                    i == 0 -> good
                    else -> scheme.onSurface
                }
                inkLine(ring, if (broken[i]) scheme.error else scheme.outlineVariant, track = true, gap = gap)
                inkLine(ring, ink, fraction, gap = gap)
            }
        }
        for ((i, group) in groups.withIndex()) {
            val cert = certs[group.first]
            val label = when {
                group.first == 0 -> stringResource(R.string.tool_site)
                group.first != group.last -> stringResource(R.string.tool_middle) + " ×" + group.count()
                cert.subject.isNotEmpty() && (cert.subject == cert.issuer || cert.subject == report.root) ->
                    stringResource(R.string.tool_root)
                else -> stringResource(R.string.tool_middle)
            }
            val info = group.map { index ->
                val item = certs[index]
                val value = when {
                    validity[index] == null -> stringResource(R.string.plot_gap)
                    now < item.notBefore -> stringResource(R.string.mt_tls_early)
                    now > item.notAfter -> stringResource(R.string.mt_tls_expired)
                    else -> stringResource(R.string.mt_days, validity[index]?.days.toString())
                }
                "${item.subject} $value"
            }.joinToString(", ")
            Column(Modifier.offset(x = unit * (centers[i] - spacing / 2)).width(unit * spacing)
                .testTag("tls-ring-$i").clickable(role = Role.Button) { open(i) }
                .semantics { contentDescription = "$label, $info" }, horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(unit * 165))
                Text(label, translate = false, textAlign = TextAlign.Center, color = scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium, fontSize = 13.sp)
            }
        }
    }
    Column(Modifier.fillMaxWidth().testTag("tls-verdict")) {
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tls-chain")
            .clickable(role = Role.Button, onClickLabel = title) { open(-1) },
            verticalArrangement = Arrangement.Center) {
            val leaf = validity.firstOrNull()
            if (leaf != null && leaf.tone != WeaveStatusTone.CRITICAL) {
                ToolNumber(stringResource(R.string.tool_days, leaf.days.toString()), numeric = false)
            }
            ToolCaption(verdict)
        }
    }
}
