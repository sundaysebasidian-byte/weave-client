package io.weave.client.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.roundToInt

internal enum class UpdateStroke { START, CHECK, DOWNLOAD, COMPLETE, BROKEN }

// The first quarter is already inked on the offer. The remaining three quarters span 0–100%.
internal fun updateReveal(stroke: UpdateStroke, progress: Float): Float = when (stroke) {
    UpdateStroke.START -> 0.25f
    UpdateStroke.DOWNLOAD -> 0.25f + 0.75f * progress.coerceIn(0f, 1f)
    UpdateStroke.CHECK -> 0.3f
    UpdateStroke.COMPLETE -> 1f
    UpdateStroke.BROKEN -> FAILED_REVEAL
}

internal fun OneStroke.updateShape(span: Float, height: Float, reveal: Float, broken: Boolean, rtl: Boolean): Int {
    val drawn = (count * reveal).roundToInt().coerceIn(2, count)
    val scale = minOf(span / 312f, height / 150f)
    shape(
        x0 = 6f * scale, x1 = span - 6f * scale,
        base = height * 0.8f - if (broken) 46f * scale else 0f,
        radius = if (broken) 0f else 62f * scale,
        window = minOf(0.5f, 150f * scale / (span - 12f * scale).coerceAtLeast(1f)),
        drift = 0f, driftPhase = 0f,
        sag = if (broken) 22f * scale else 0f, sagSpan = 0.28f,
        drawn = if (broken) drawn else count,
    )
    if (rtl) for (i in 0 until if (broken) drawn else count) x[i] = span - x[i]
    return drawn
}

@Composable
internal fun UpdateStrand(
    stroke: UpdateStroke,
    percent: Int,
    busy: Boolean,
    artInk: Color?,
    modifier: Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val broken = stroke == UpdateStroke.BROKEN
    val ink = if (broken) scheme.error else artInk ?: scheme.onSurface
    val track = artInk?.copy(alpha = 0.45f) ?: scheme.outlineVariant
    val progress = percent / 100f
    val target = updateReveal(stroke, progress)
    val motion = homeMotionAllowed()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val animated = when {
        !motion -> null
        stroke == UpdateStroke.CHECK && lifecycle.isAtLeast(Lifecycle.State.RESUMED) ->
            rememberInfiniteTransition(label = "update-check").animateFloat(
                0.25f, 0.38f, infiniteRepeatable(tween(1250), RepeatMode.Reverse), label = "ink",
            )
        stroke == UpdateStroke.DOWNLOAD ->
            animateFloatAsState(target, tween(150, easing = LinearEasing), label = "download")
        else -> null
    }
    val semantics = when {
        stroke == UpdateStroke.DOWNLOAD -> Modifier.testTag("app-update-progress").progressSemantics(progress)
        busy -> Modifier.testTag("app-update-progress").progressSemantics()
        else -> Modifier
    }
    val line = remember { OneStroke(260) }
    val path = remember { Path() }
    Canvas(modifier.then(semantics)) {
        val drawn = line.updateShape(size.width, size.height, animated?.value ?: target, broken,
            layoutDirection == LayoutDirection.Rtl)
        val complete = stroke == UpdateStroke.COMPLETE
        line.taper(drawn, if (artInk == null) 4.6.dp.toPx() else 6.dp.toPx(), 1.1.dp.toPx())
        if (!broken && !complete) {
            path.rewind()
            path.moveTo(line.x[0], line.y[0])
            for (i in 1 until line.count) path.lineTo(line.x[i], line.y[i])
            drawPath(path, track, style = Stroke(2.dp.toPx()))
        }
        for (i in 1 until drawn) {
            val start = Offset(line.x[i - 1], line.y[i - 1])
            val end = Offset(line.x[i], line.y[i])
            drawLine(ink, start, end, line.width[i - 1], StrokeCap.Round)
        }
        if (!complete) drawCircle(ink, 4.5.dp.toPx(), Offset(line.x[drawn - 1], line.y[drawn - 1]))
    }
}
