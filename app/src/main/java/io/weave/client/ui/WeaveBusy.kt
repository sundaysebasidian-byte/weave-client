package io.weave.client.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val TRAIL = 0.42f
private const val SAMPLES = 48

/** Work in progress: the home page's one stroke in miniature, written over and over. */
@Composable
internal fun WeaveBusy(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val moving = homeMotionAllowed()
    val head = rememberInfiniteTransition(label = "busy").animateFloat(
        0f, 1f + TRAIL, infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart), label = "busy",
    )
    Spacer(
        modifier.defaultMinSize(24.dp, 24.dp).progressSemantics().drawWithCache {
            val pen = Stroke((size.minDimension / 11f).coerceIn(1.2.dp.toPx(), 2.dp.toPx()), cap = StrokeCap.Round)
            val span = size.width - pen.width
            val radius = minOf(size.height, size.width) * 0.27f
            val base = size.height / 2f + radius * 0.8f
            val line = Path()
            for (i in 0..SAMPLES) {
                val u = i.toFloat() / SAMPLES
                val turn = (2 * PI).toFloat() * ((u - 0.2f) / 0.6f).coerceIn(0f, 1f)
                val x = pen.width / 2f + span * u + radius * sin(turn)
                val y = base - radius * 0.8f * (1f - cos(turn))
                if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
            }
            val measure = PathMeasure().apply { setPath(line, false) }
            val trail = Path()
            onDrawBehind {
                drawPath(line, color, alpha = if (moving) 0.2f else 0.8f, style = pen)
                if (!moving) return@onDrawBehind
                val at = head.value
                trail.rewind()
                measure.getSegment((at - TRAIL).coerceAtLeast(0f) * measure.length, at.coerceAtMost(1f) * measure.length, trail, true)
                drawPath(trail, color, style = pen)
            }
        },
    )
}
