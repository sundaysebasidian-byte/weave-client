package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.R

internal enum class EvidenceTone { QUIET, RUNNING, OBSERVED, UNKNOWN, ATTENTION, EXPOSURE, FAILED }

@Composable
private fun EvidenceTone.ink(): Color = when (this) {
    EvidenceTone.QUIET -> MaterialTheme.colorScheme.onSurfaceVariant
    EvidenceTone.RUNNING -> MaterialTheme.colorScheme.primary
    EvidenceTone.OBSERVED -> weaveToneColor(WeaveStatusTone.POSITIVE)
    EvidenceTone.UNKNOWN, EvidenceTone.ATTENTION -> weaveToneColor(WeaveStatusTone.CAUTION)
    EvidenceTone.EXPOSURE, EvidenceTone.FAILED -> weaveToneColor(WeaveStatusTone.CRITICAL)
}

@Composable
internal fun DiagnosticStatusStrip(title: String, status: String?, tone: EvidenceTone) {
    val ink = tone.ink()
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(WeaveUiTokens.evidenceTileRadius))
            .background(ink.copy(alpha = 0.09f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(ink, CircleShape))
        Text(title, modifier = Modifier.weight(1f), translate = false, style = MaterialTheme.typography.labelMedium)
        status?.let { Text(it, color = ink, translate = false, style = MaterialTheme.typography.labelMedium) }
    }
}

@Composable
internal fun EvidenceRing(
    areas: List<EvidenceArea>, current: EvidenceArea?, covered: Int, running: Boolean,
    onSelect: (DiagnosticSection) -> Unit, onRun: () -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val selectSegment = rememberUpdatedState(onSelect)
    val quiet = MaterialTheme.colorScheme.outlineVariant
    val amber = weaveAmberMark()
    val inks = areas.map {
        when (it.metric.second) {
            EvidenceTone.QUIET -> quiet
            EvidenceTone.UNKNOWN, EvidenceTone.ATTENTION -> amber
            else -> it.metric.second.ink()
        }
    }
    val coverage = stringResource(R.string.privacy_coverage, covered, areas.size)
    val review = localizedContentDescription("需复核")
    @Composable
    fun Label(index: Int, modifier: Modifier) {
        val area = areas[index]
        val active = area == current
        val status = when (area.metric.second) {
            EvidenceTone.EXPOSURE, EvidenceTone.ATTENTION -> "$review, "
            else -> ""
        }
        Box(modifier.heightIn(min = 48.dp)
            .testTag("evidence-${area.section.name}")
            .clickable(role = Role.Button) { onSelect(area.section) }
            .semantics {
                selected = active
                contentDescription = "${area.label}, $status${area.metric.first}"
            }, contentAlignment = Alignment.Center) {
            Text(area.shortLabel, translate = false, style = MaterialTheme.typography.labelLarge,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        }
    }
    BoxWithConstraints(Modifier.widthIn(max = 384.dp).fillMaxWidth()) {
        val diameter = minOf(maxWidth * 0.68f, maxWidth - 96.dp)
        val side = (maxWidth - diameter) / 2
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth()) {
                Label(4, Modifier.weight(1f))
                Label(0, Modifier.weight(1f))
            }
            Box(Modifier.fillMaxWidth().height(diameter), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().testTag("evidence-ring")
                    .pointerInput(rtl, diameter) {
                        val radius = diameter.toPx() / 2 - 9.dp.toPx()
                        detectTapGestures { point ->
                            val index = evidenceAt(point.x - size.width / 2f, point.y - size.height / 2f,
                                radius, 39.dp.toPx(), rtl)
                            if (index != null) selectSegment.value(areas[index].section)
                        }
                    }) {
                    val radius = size.height / 2 - 9.dp.toPx()
                    val arc = Size(radius * 2, radius * 2)
                    val origin = center - Offset(radius, radius)
                    val step = 360f / areas.size
                    for ((i, area) in areas.withIndex()) {
                        val tone = area.metric.second
                        val start = -90f + (if (rtl) areas.lastIndex - i else i) * step + 5f
                        val span = step - 10f
                        val width = when (tone) {
                            EvidenceTone.FAILED -> 3.dp
                            EvidenceTone.QUIET -> 6.dp
                            else -> 10.dp
                        }
                        val pieces = when (tone) {
                            EvidenceTone.ATTENTION, EvidenceTone.EXPOSURE, EvidenceTone.UNKNOWN -> 3
                            EvidenceTone.RUNNING -> 5
                            else -> 1
                        }
                        val sweep = (span - (pieces - 1) * 9f) / pieces
                        repeat(pieces) { part ->
                            drawArc(inks[i], start + part * (sweep + 9f), sweep, false, origin, arc,
                                style = Stroke(width.toPx(), cap = StrokeCap.Round))
                        }
                        if (area == current) {
                            val inset = 11.dp.toPx()
                            drawArc(inks[i], start + span / 2 - 6f, 12f, false, origin + Offset(inset, inset),
                                Size(arc.width - inset * 2, arc.height - inset * 2), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                        }
                    }
                }
                Label(3, Modifier.width(side).align(Alignment.CenterStart).offset(y = diameter * 0.14f))
                Label(1, Modifier.width(side).align(Alignment.CenterEnd).offset(y = diameter * 0.14f))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$covered/${areas.size}", Modifier.clearAndSetSemantics { contentDescription = coverage },
                        translate = false, style = MaterialTheme.typography.headlineLarge.merge(TabularNumbers)
                            .copy(textDirection = TextDirection.Ltr))
                    Box(contentAlignment = Alignment.Center) {
                        HeaderActionButton(if (running) WeaveIcons.Stop else WeaveIcons.Start,
                            localizedContentDescription(if (running) "取消检测" else "运行完整检测"), onRun,
                            Modifier.testTag(if (running) "diagnostic-dismiss-or-cancel" else "diagnostic-start"),
                            emphasized = true)
                        if (running) androidx.compose.material3.CircularProgressIndicator(
                            Modifier.size(50.dp), strokeWidth = 2.dp)
                    }
                }
            }
            Label(2, Modifier.fillMaxWidth(0.62f))
        }
    }
}

@Composable
internal fun EvidenceAreaCard(area: EvidenceArea, open: () -> Unit) {
    val (reading, tone) = area.metric
    val ink = tone.ink()
    WeaveToolSection(Modifier.testTag("evidence-detail").clickable(role = Role.Button, onClick = open)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WeaveIconTile(area.icon, container = ink.copy(alpha = 0.12f), tint = ink)
            Text(area.label, Modifier.weight(1f), translate = false, fontWeight = FontWeight.SemiBold)
            if (tone == EvidenceTone.ATTENTION || tone == EvidenceTone.EXPOSURE) {
                Text(localizedContentDescription("需复核"), Modifier.fillMaxWidth(0.38f), translate = false,
                    textAlign = TextAlign.End, color = ink, style = MaterialTheme.typography.labelLarge)
            }
        }
        WeaveInsetDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(reading, Modifier.weight(1f), translate = false, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = readingDirection(reading)))
            Icon(WeaveIcons.Next, null, Modifier.size(18.dp).mirrorInRtl(), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Numeric labels beside the bar are the accessible values; meters are purely decorative. */
@Composable
internal fun DiagnosticMeasureBar(
    fraction: Float, split: Boolean = false, color: Color = MaterialTheme.colorScheme.primary,
) {
    val track = if (split) MaterialTheme.colorScheme.secondary.copy(alpha = 0.60f)
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.13f)
    val segment = color.copy(alpha = 0.80f)
    Canvas(
        Modifier.fillMaxWidth().height(WeaveUiTokens.evidenceMeterHeight)
            .clip(RoundedCornerShape(WeaveUiTokens.evidenceMeterHeight)),
    ) {
        drawRect(track)
        val length = size.width * fraction
        if (length > 0f) {
            val start = if (layoutDirection == LayoutDirection.Rtl) size.width - length else 0f
            drawRect(segment, topLeft = Offset(start, 0f), size = Size(length, size.height))
        }
    }
}
