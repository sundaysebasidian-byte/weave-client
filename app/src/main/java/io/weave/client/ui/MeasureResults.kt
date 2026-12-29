package io.weave.client.ui

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.weave.client.R
import io.weave.client.core.diagnostics.DiagnosisStep
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.core.diagnostics.MtuReport
import io.weave.client.core.diagnostics.TraceReport
import kotlinx.coroutines.delay

internal fun measureFailureTone(reason: FailureReason) = when (reason) {
    FailureReason.REJECTED, FailureReason.CONTROL, FailureReason.UNSUPPORTED -> WeaveStatusTone.CAUTION
    else -> WeaveStatusTone.CRITICAL
}

@Composable
internal fun ReadingBar(label: String, value: String, fraction: Float?, ink: Color = MaterialTheme.colorScheme.primary) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.weight(1f), translate = false, style = MaterialTheme.typography.titleSmall)
            Text(value, Modifier.widthIn(max = 152.dp), translate = false,
                style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers).copy(textDirection = readingDirection(value)))
        }
        if (fraction != null) WeaveMeterBar(fraction, Modifier.fillMaxWidth().mirrorInRtl(), ink, height = 6.dp)
    }
}

/** There is one final throughput sample per transfer. While it runs, only elapsed time is known. */
@Composable
internal fun TransferTimer(label: String, started: Long) {
    var elapsed by remember(started) { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(started, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                elapsed = SystemClock.elapsedRealtime() - started
                delay(250)
            }
        }
    }
    Column(Modifier.fillMaxWidth().testTag("speed-active"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ToolNumber(compactReading(elapsed / 1000.0, 1) + " s")
        ToolCaption(label)
    }
}

@Composable
internal fun Reachability(label: String, step: DiagnosisStep?, unsupported: String? = null) {
    val tone = when {
        step == null -> WeaveStatusTone.CAUTION
        step.failed -> measureFailureTone(step.reason ?: FailureReason.OTHER)
        // This row answers whether it gets through. A slow answer still does.
        step.state == DiagnosisStep.State.OK -> WeaveStatusTone.POSITIVE
        else -> stepReadingTone(step)
    }
    val icon = when (step?.state) {
        DiagnosisStep.State.OK -> WeaveIcons.Check
        DiagnosisStep.State.SKIPPED -> WeaveIcons.Info
        else -> WeaveIcons.Cross
    }
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = weaveToneColor(tone))
        StepRow(label, step?.let { stepText(it) } ?: requireNotNull(unsupported), tone)
    }
}

@Composable
internal fun MtuResult(result: MtuReport) {
    val path = result.pathMtu?.takeIf { it > 0 }
    val link = result.linkMtu.takeIf { it > 0 }
    val peak = maxOf(link ?: 0, path ?: 0).toDouble()
    WeaveToolSection(modifier = Modifier.testTag("mtu-result")) {
        ReadingBar(stringResource(R.string.mt_mtu_path), path?.toString() ?: stringResource(R.string.mt_mtu_unknown),
            meterFraction(path?.toDouble(), peak),
            if (result.atLinkLimit) weaveToneColor(WeaveStatusTone.POSITIVE) else MaterialTheme.colorScheme.primary)
        if (link != null) ReadingBar(stringResource(R.string.mt_mtu_link), link.toString(),
            meterFraction(link.toDouble(), peak), MaterialTheme.colorScheme.secondary)
    }
}

/** The point follows the row height, including wrapped addresses and large fonts. */
@Composable
internal fun Modifier.pathPoint(first: Boolean, last: Boolean, hollow: Boolean, ink: Color): Modifier {
    val track = MaterialTheme.colorScheme.outlineVariant
    return drawBehind {
        val inset = 10.dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - inset else inset
        val radius = 5.dp.toPx()
        if (!first) drawLine(track, Offset(x, 0f), Offset(x, center.y - radius), 2.dp.toPx())
        if (!last) drawLine(track, Offset(x, center.y + radius), Offset(x, size.height), 2.dp.toPx())
        if (hollow) drawCircle(ink, radius, Offset(x, center.y), style = Stroke(1.6.dp.toPx()))
        else drawCircle(ink, radius, Offset(x, center.y))
    }.padding(start = 26.dp)
}

@Composable
internal fun TraceResult(result: TraceReport, open: (Int) -> Unit) {
    val peak = result.hops.mapNotNull { it.bestMs }.filter { it.isFinite() }.maxOrNull() ?: 0.0
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    WeaveToolSection(title = result.address, translateTitle = false, modifier = Modifier.testTag("trace-result")) {
        Column {
            result.hops.forEachIndexed { index, hop ->
                val delay = hop.bestMs?.takeIf { it.isFinite() && it >= 0 }
                val ink = delay?.let { weaveToneColor(latencyTone(it.toLong())) } ?: muted
                Row(Modifier.fillMaxWidth().testTag("trace-hop-${hop.ttl}").clickable { open(index) }
                    .pathPoint(index == 0, index == result.hops.lastIndex, delay == null, ink)
                    .heightIn(min = 48.dp).padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1.2f)) {
                        Text(hop.ttl.toString(), color = muted, translate = false, style = MaterialTheme.typography.labelSmall)
                        Text(hop.address.ifEmpty { stringResource(R.string.mt_silent) }, translate = false,
                            style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.ContentOrLtr),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (delay != null) {
                            val time = compactReading(delay, if (delay < 10) 1 else 0) + " ms"
                            Text(if (hop.lost > 0) "$time · ${hop.timesMs.size}/${hop.sent}" else time,
                                color = ink, translate = false, style = MaterialTheme.typography.labelMedium.merge(TabularNumbers)
                                    .copy(textDirection = TextDirection.Ltr))
                            meterFraction(delay, peak)?.let { WeaveMeterBar(it, Modifier.fillMaxWidth().mirrorInRtl(), ink) }
                        } else if (hop.address.isNotEmpty()) {
                            Text(stringResource(R.string.mt_silent), translate = false, color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (!result.reached) Text(stringResource(R.string.mt_unreached), color = weaveToneColor(WeaveStatusTone.CAUTION),
            style = MaterialTheme.typography.bodySmall, translate = false)
    }
}
