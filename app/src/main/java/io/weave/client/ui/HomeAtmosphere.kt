package io.weave.client.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp

/**
 * Light around the primary action: an orbiting arc while a connection is being made, one soft
 * breath of the disc's own ink the moment it connects, and a faint pool under it while connected.
 */
@Composable
internal fun Modifier.primaryActionLight(connecting: Boolean, connected: Boolean): Modifier {
    val scheme = MaterialTheme.colorScheme
    if (LocalMonetPainting.current != null) {
        return if (connecting) connectingActionOrbit(scheme.onSurface, connectingOrbit()) else this
    }
    // A disconnect can cancel the breath at any fraction. Never draw that stale frame at rest.
    val halo = remember(connected) { Animatable(0f) }
    val wasConnected = remember { booleanArrayOf(connected) }
    LaunchedEffect(connected) {
        val rising = connected && !wasConnected[0]
        wasConnected[0] = connected
        if (rising) {
            halo.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
        }
    }
    val lit = animateFloatAsState(if (connected) 1f else 0f, tween(900, easing = FastOutSlowInEasing), label = "action-lit")
    val ink = scheme.primary
    val orbitModifier = if (connecting) {
        val angle = connectingOrbit()
        Modifier.connectingActionOrbit(scheme.primary, angle)
    } else Modifier
    // The orbit wraps the disc's other effects, so it is still drawn last.
    return then(orbitModifier).drawWithCache {
        val radius = size.minDimension / 2f
        if (radius <= 0f) return@drawWithCache onDrawWithContent { drawContent() }
        val center = Offset(size.width / 2f, size.height / 2f)
        val poolRadius = radius * 1.5f
        val pool = Brush.radialGradient(
            0.55f to ink.copy(alpha = 0.12f), 1f to Color.Transparent,
            center = center, radius = poolRadius,
        )
        val haloRadius = radius * 1.3f
        val haloBrush = Brush.radialGradient(
            listOf(ink.copy(alpha = 0.16f), Color.Transparent),
            center = center, radius = haloRadius,
        )
        onDrawWithContent {
            val l = lit.value
            if (l > 0f) drawCircle(pool, poolRadius, center, alpha = l)
            val h = halo.value
            if (h > 0f && h < 1f) {
                // Scale a fixed shader about the disc centre; do not allocate a shader per frame.
                scale(1f + 0.8f * h, pivot = center) {
                    drawCircle(haloBrush, haloRadius, center, alpha = 1f - h)
                }
            }
            drawContent()
        }
    }
}

private fun Modifier.connectingActionOrbit(arc: Color, angle: State<Float>): Modifier = drawWithCache {
    val center = Offset(size.width / 2f, size.height / 2f)
    val ring = size.minDimension / 2f + 3.5.dp.toPx()
    val topLeft = Offset(center.x - ring, center.y - ring)
    val arcSize = Size(ring * 2f, ring * 2f)
    val stroke = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round)
    val brush = Brush.sweepGradient(
        0f to Color.Transparent,
        0.28f to arc.copy(alpha = 0.95f),
        0.3f to Color.Transparent,
        center = center,
    )
    // The angle changes every frame; reading it here leaves the cached shader intact.
    onDrawWithContent {
        drawContent()
        rotate(angle.value, center) {
            drawArc(brush, startAngle = 0f, sweepAngle = 110f, useCenter = false,
                topLeft = topLeft, size = arcSize, style = stroke)
        }
    }
}

/**
 * The palette's own secondary hue lifted to a clear tone that means "live": connected strands,
 * the connected action and its light. Neutral palettes stay neutral.
 */
@Composable
internal fun weaveLiveTone(): Color {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.35f
    return remember(scheme.secondary, dark) { scheme.secondary.liftedTone(dark) }
}

private fun Color.liftedTone(dark: Boolean): Color = adjustHsv { hsv ->
    hsv[1] = maxOf(hsv[1], if (dark) 0.40f else 0.50f)
    hsv[2] = if (dark) maxOf(hsv[2], 0.84f) else hsv[2].coerceIn(0.46f, 0.58f)
}

private inline fun Color.adjustHsv(block: (FloatArray) -> Unit): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(toArgb(), hsv)
    // Grey palettes have no hue to lift; boosting them would invent one.
    if (hsv[1] < 0.06f) return this
    block(hsv)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

@Composable
private fun connectingOrbit(): State<Float> {
    val transition = rememberInfiniteTransition(label = "action-orbit")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "action-orbit-angle",
    )
}
