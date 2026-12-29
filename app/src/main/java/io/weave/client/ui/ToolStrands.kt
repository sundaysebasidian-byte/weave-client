package io.weave.client.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.weave.client.R
import kotlin.math.roundToInt

internal fun DrawScope.toolPoint(x: Float, y: Float): Offset =
    Offset(toolX(x, layoutDirection == LayoutDirection.Rtl), y) * (size.width / 360f)

internal fun DrawScope.inkLine(
    line: OneStroke, color: Color, fraction: Float = 1f, track: Boolean = false,
    gap: IntRange = IntRange.EMPTY,
) {
    val scale = size.width / 360f
    val last = ((line.count - 1) * fraction.coerceIn(0f, 1f)).roundToInt()
    if (last == 0) return
    if (track) {
        // One path: some themes use a translucent track, and separate segments would show their joints.
        val path = Path()
        for (i in 0..last) {
            val point = toolPoint(line.x[i], line.y[i])
            if (i == 0 || i in gap) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
        }
        drawPath(path, color, style = Stroke(2f * scale, cap = StrokeCap.Round, join = StrokeJoin.Round))
        return
    }
    for (i in 1..last) {
        if (i in gap) continue
        val width = line.width[(i - 1) * (line.count - 1) / last]
        drawLine(color, toolPoint(line.x[i - 1], line.y[i - 1]), toolPoint(line.x[i], line.y[i]),
            width * scale, StrokeCap.Round)
    }
}

@Composable
internal fun ToolMotifPicture(
    kind: ToolMotif, description: String, active: Boolean = true,
    ink: Color = MaterialTheme.colorScheme.onSurface,
) {
    val line = remember(kind, active) { toolMotif(kind, active) }
    val compact = kind != ToolMotif.PASS
    Box(Modifier.fillMaxWidth(), Alignment.Center) {
        Canvas(Modifier.widthIn(max = if (compact) 300.dp else 420.dp).fillMaxWidth().aspectRatio(3f)
            .semantics { contentDescription = description }) {
            val split = !active && kind != ToolMotif.GUARD
            inkLine(line, ink, gap = if (split) 108..132 else IntRange.EMPTY)
            if (kind == ToolMotif.LINK || split) {
                for (i in if (split) listOf(107, 132) else listOf(0, line.count - 1)) {
                    drawCircle(ink, 5.dp.toPx(), toolPoint(line.x[i], line.y[i]))
                }
            }
        }
    }
}

@Composable
internal fun LooseStrands(description: String) {
    val ends = remember { listOf(looseEnd(false), looseEnd(true)) }
    val ink = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().aspectRatio(2f).semantics { contentDescription = description }) {
        for (line in ends) {
            inkLine(line, ink)
            drawCircle(ink, 5.dp.toPx(), toolPoint(line.x.last(), line.y.last()))
        }
    }
}

/** A moving thread reports activity only. It never interpolates a speed or an ETA. */
@Composable
internal fun ToolActivity(title: String, running: Boolean, failure: String? = null, cancelled: String? = null) {
    val scheme = MaterialTheme.colorScheme
    val status = failure ?: cancelled ?: localizedContentDescription(if (running) "检测中…" else "未检测")
    val description = stringResource(R.string.tool_summary, title, status)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val phase = if (running && homeMotionAllowed() && lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
        rememberInfiniteTransition(label = "thread").animateFloat(
            0f, 6.2831855f, infiniteRepeatable(tween(3800, easing = LinearEasing)), label = "drift")
    } else null
    val line = remember { OneStroke(180) }
    Canvas(Modifier.fillMaxWidth().aspectRatio(2f).semantics { contentDescription = description }) {
        if (failure != null) {
            val count = line.updateShape(360f, 180f, FAILED_REVEAL, true, false)
            line.taper(count, 5f, 1.2f)
            for (i in 1 until count) drawLine(scheme.error, toolPoint(line.x[i - 1], line.y[i - 1]),
                toolPoint(line.x[i], line.y[i]), line.width[i] * size.width / 360, StrokeCap.Round)
            drawCircle(scheme.error, 5.dp.toPx(), toolPoint(line.x[count - 1], line.y[count - 1]))
        } else {
            line.shape(8f, 352f, 90f, 0f, .5f, if (running) 17f else 9f, phase?.value ?: 0f)
            line.taper(line.count, 5f, 1.2f)
            inkLine(line, if (running) scheme.onSurface else
                // Opaque: the segments overlap, so a translucent ink would show stripes.
                scheme.onSurfaceVariant.copy(alpha = .46f).compositeOver(scheme.background))
        }
    }
    if (failure != null) ToolNumber(failure, Modifier.padding(horizontal = 20.dp).testTag("measure-failure"), 34, numeric = false)
}
