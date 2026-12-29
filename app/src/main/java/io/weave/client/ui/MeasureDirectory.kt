package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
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
    val scheme = MaterialTheme.colorScheme
    val ink = scheme.onSurface
    val good = weaveToneColor(WeaveStatusTone.POSITIVE)
    val figure = remember(tool) { measureFigure(tool) }
    Canvas(modifier.height(62.dp)) {
        val scale = minOf(size.width / 360, size.height / MEASURE_FIGURE_HEIGHT)
        inset((size.width - 360 * scale) / 2, (size.height - MEASURE_FIGURE_HEIGHT * scale) / 2) {
            for ((i, line) in figure.lines.withIndex()) {
                // As on the result page: the site's own ring is green and each ring passes over the next.
                val gap = if (tool == MeasureTool.TLS && i > 0) 103..111 else IntRange.EMPTY
                inkLine(line, if (tool == MeasureTool.TLS && i == 0) good else ink, gap = gap)
            }
            for (dot in figure.dots) {
                val center = toolPoint(dot.x, dot.y)
                drawCircle(if (dot.hollow) scheme.surface else ink, 3.5.dp.toPx(), center)
                if (dot.hollow) drawCircle(scheme.onSurfaceVariant, 3.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}
