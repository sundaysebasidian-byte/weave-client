package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.weave.client.R

@Composable
internal fun MeasureDirectory(open: (MeasureTool) -> Unit) {
    val single = LocalDensity.current.fontScale >= 1.3f
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(WeavePagePadding),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MeasureTool.entries.chunked(if (single) 1 else 2).forEach { group ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (tool in group) {
                    val description = stringResource(tool.title)
                    val label = when (tool) {
                        MeasureTool.COMPARE -> description
                        MeasureTool.SPEED -> stringResource(R.string.plot_speed)
                        MeasureTool.UDP -> "UDP · NAT"
                        MeasureTool.TLS -> stringResource(R.string.plot_tls)
                        MeasureTool.PATH -> stringResource(R.string.plot_trace)
                        MeasureTool.BATCH -> stringResource(R.string.plot_batch)
                        MeasureTool.ENTRIES -> stringResource(R.string.plot_entries)
                    }
                    LiquidGlassPanel(
                        Modifier.weight(1f).fillMaxHeight().testTag("measure-${tool.name.lowercase()}")
                            .semantics { contentDescription = description },
                        shape = RoundedCornerShape(WeaveUiTokens.radiusLarge), elevation = 0.dp,
                        onClick = { open(tool) },
                    ) {
                        if (group.size == 1) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(label, Modifier.weight(1f), translate = false, fontWeight = FontWeight.SemiBold)
                                MeasureDrawing(tool, Modifier.fillMaxWidth(0.4f))
                            }
                        } else {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                MeasureDrawing(tool, Modifier.fillMaxWidth())
                                Text(label, translate = false, style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MeasureDrawing(tool: MeasureTool, modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outlineVariant
    val good = weaveToneColor(WeaveStatusTone.POSITIVE)
    val warm = weaveToneColor(WeaveStatusTone.CAUTION)
    Canvas(modifier.height(60.dp).mirrorInRtl()) {
        val w = minOf(size.width - 12.dp.toPx(), 135.dp.toPx())
        val h = size.height * 0.72f
        fun at(x: Float, y: Float) = center + Offset(w * (x - 0.5f), h * (y - 0.5f))
        val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
        val dot = 4.dp.toPx()
        when (tool) {
            MeasureTool.COMPARE -> repeat(3) { i ->
                val end = 1f - i * 0.23f
                drawLine(line, at(0f, i / 2f), at(end, i / 2f), stroke.width, StrokeCap.Round)
                drawCircle(if (i == 0) warm else good, dot, at(end * 0.72f, i / 2f))
            }
            MeasureTool.SPEED -> measureDial(ink, h * 0.72f)
            MeasureTool.UDP -> {
                drawCircle(ink, h * 0.45f, style = stroke)
                drawCircle(ink, dot)
                repeat(17) { i ->
                    val point = at(i / 16f, 0.5f)
                    if (kotlin.math.abs(point.x - center.x) > h * 0.5f) drawCircle(good, 1.5.dp.toPx(), point)
                }
            }
            MeasureTool.TLS -> {
                val radius = minOf(w / 8, h / 3)
                repeat(3) { i ->
                    val point = at(0.5f + (i - 1) * 0.34f, 0.5f)
                    if (i < 2) drawLine(ink, point + Offset(radius, 0f),
                        point + Offset(w * 0.34f - radius, 0f), stroke.width)
                    drawCircle(if (i == 2) good else ink, radius, point, style = stroke)
                }
            }
            MeasureTool.PATH -> {
                var last = at(0f, 0.9f)
                drawCircle(ink, dot, last)
                listOf(0.15f, 0.73f, 0.05f).forEachIndexed { i, y ->
                    val point = at((i + 1) / 3f, y)
                    drawProbeSegment(last, point, ink)
                    drawCircle(if (i == 1) warm else ink, dot, point)
                    last = point
                }
            }
            MeasureTool.BATCH -> listOf(0.5f, 0.9f, 0.3f, 0.7f).forEachIndexed { i, end ->
                drawLine(if (i == 1) good else line, at(0f, i / 3f), at(end, i / 3f),
                    strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
            }
            MeasureTool.ENTRIES -> repeat(3) { row ->
                repeat(5) { column ->
                    val point = at(column / 4f, row / 2f)
                    if (row == column) drawCircle(line, dot, point, style = stroke)
                    else drawCircle(good, dot, point)
                }
            }
        }
    }
}
