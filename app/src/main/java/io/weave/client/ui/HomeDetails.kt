package io.weave.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.LocalWeavePalette

/** The two folded strokes share the weight of the wordmark. */
@Composable
internal fun WeaveMonogram() {
    val ink = MaterialTheme.colorScheme.onSurface
    val accent = when (LocalWeavePalette.current) {
        WeavePalette.MINIMAL_LIGHT -> Color(0xFF217F84)
        WeavePalette.MINIMAL_DARK -> Color(0xFF92DBCF)
        else -> MaterialTheme.colorScheme.secondary
    }
    Box(Modifier.size(26.dp, 22.dp).drawWithCache {
        val unit = size.width / 26f
        fun fold(start: Float) = Path().apply {
            moveTo(start * unit, 4f * unit)
            lineTo((start + 5.2f) * unit, 16.8f * unit)
            cubicTo((start + 5.95f) * unit, 18.75f * unit, (start + 8.1f) * unit, 18.75f * unit,
                (start + 8.9f) * unit, 16.8f * unit)
            lineTo((start + 14.2f) * unit, 4f * unit)
        }
        val left = fold(2.4f)
        val right = fold(9.4f)
        val stroke = Stroke(3.6f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val ribbon = Brush.horizontalGradient(
            0.36f to accent, 0.52f to ink, 0.74f to accent,
        )
        onDrawBehind {
            drawPath(left, ink, style = stroke)
            drawPath(right, ribbon, style = stroke)
        }
    })
}

/** Static light on the trailing edge of the header. No dependency on the tunnel or traffic. */
@Composable
internal fun HeaderLight(modifier: Modifier, intensity: Float = 1f) {
    val palette = LocalWeavePalette.current
    if (palette != WeavePalette.MINIMAL_LIGHT && palette != WeavePalette.MINIMAL_DARK) return
    val dark = palette == WeavePalette.MINIMAL_DARK
    Box(modifier.drawWithCache {
        val radius = minOf(size.width * 0.84f, size.height * 1.12f)
        val origin = Offset(size.width + radius * 0.16f, -radius * 0.15f)
        val blue = if (dark) Color(0xFF516EC3) else Color(0xFF97B0E0)
        val jade = if (dark) Color(0xFF36B5AF) else Color(0xFF62C7CF)
        val pearl = if (dark) Color(0xFFADDCF4) else Color.White
        val refraction = Brush.radialGradient(
            0f to jade.copy(alpha = 0.08f),
            0.36f to jade.copy(alpha = 0.23f),
            0.51f to blue.copy(alpha = 0.21f),
            0.61f to blue.copy(alpha = 0.28f),
            0.658f to jade.copy(alpha = 0.22f),
            0.666f to pearl.copy(alpha = if (dark) 0.24f else 0.72f),
            0.67f to pearl.copy(alpha = if (dark) 0.55f else 0.98f),
            0.674f to blue.copy(alpha = 0.18f),
            0.72f to jade.copy(alpha = 0.12f),
            1f to jade.copy(alpha = 0f),
            center = origin, radius = radius,
        )
        val glint = Brush.radialGradient(
            0f to Color.White.copy(alpha = if (dark) 0.68f else 0.96f),
            0.15f to Color(0xFFFFE7C2).copy(alpha = if (dark) 0.32f else 0.72f),
            0.52f to Color(0xFFF8C3B7).copy(alpha = if (dark) 0.12f else 0.26f),
            1f to Color(0xFFF8C3B7).copy(alpha = 0f),
            center = origin + Offset(-0.49f, 0.46f) * radius, radius = radius * 0.31f,
        )
        onDrawBehind {
            scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
                drawRect(refraction, alpha = intensity)
                drawRect(glint, alpha = intensity)
            }
        }
    })
}
