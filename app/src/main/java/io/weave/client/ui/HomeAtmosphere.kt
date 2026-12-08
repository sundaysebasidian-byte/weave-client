package io.weave.client.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import io.weave.client.domain.ConnectionState

/**
 * A soft bloom of light behind the status and the weave that takes the connection's color: a
 * faint wash at rest, a slow breath while connecting, a fuller glow once connected and a muted
 * warning tone after a failure. Each change is one finite transition except the connecting
 * breath, which ends with the attempt. Everything is read in the draw phase.
 */
@Composable
internal fun ConnectionAura(state: ConnectionState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.35f
    val target = when (state) {
        ConnectionState.CONNECTED -> scheme.secondary
        ConnectionState.CONNECTING -> scheme.primary
        ConnectionState.ERROR -> scheme.error
        ConnectionState.DISCONNECTED -> scheme.primary
    }.let { remember(it, dark) { it.auraTone(dark) } }
    val color = animateColorAsState(target, tween(900, easing = FastOutSlowInEasing), label = "aura-color")
    val strength = animateFloatAsState(
        when (state) {
            ConnectionState.CONNECTED -> 1f
            ConnectionState.CONNECTING -> 0.8f
            ConnectionState.ERROR -> 0.46f
            ConnectionState.DISCONNECTED -> 0.34f
        },
        tween(1100, easing = FastOutSlowInEasing),
        label = "aura-strength",
    )
    val breath = if (state == ConnectionState.CONNECTING) connectingBreath() else IdleBreath
    val base = if (dark) 0.22f else 0.34f
    Spacer(
        modifier = modifier.drawWithCache {
            if (size.width <= 0f || size.height <= 0f) return@drawWithCache onDrawBehind {}
            val center = Offset(size.width * 0.5f, size.height * 0.3f)
            val radius = size.width * 0.98f
            val second = Offset(size.width * 0.86f, size.height * 0.08f)
            val r2 = size.width * 0.55f
            var lastColor = Color.Unspecified
            var wash: Brush? = null
            var counterLight: Brush? = null
            onDrawBehind {
                // Read animated state in draw phase only so color transitions never invalidate drawWithCache.
                val s = strength.value * breath.value
                if (s <= 0.005f) return@onDrawBehind
                val c = color.value
                val cachedWash = wash
                val cachedCounter = counterLight
                val currentWash: Brush
                val currentCounter: Brush
                if (c != lastColor || cachedWash == null || cachedCounter == null) {
                    lastColor = c
                    currentWash = Brush.radialGradient(
                        0f to c.copy(alpha = base),
                        0.45f to c.copy(alpha = base * 0.42f),
                        1f to Color.Transparent,
                        center = center,
                        radius = radius,
                    )
                    currentCounter = Brush.radialGradient(
                        listOf(c.copy(alpha = base * 0.5f), Color.Transparent),
                        center = second,
                        radius = r2,
                    )
                    wash = currentWash
                    counterLight = currentCounter
                } else {
                    currentWash = cachedWash
                    currentCounter = cachedCounter
                }
                drawCircle(brush = currentWash, radius = radius, center = center, alpha = s)
                drawCircle(brush = currentCounter, radius = r2, center = second, alpha = s)
            }
        },
    )
}

private val IdleBreath: State<Float> = mutableFloatStateOf(1f)

@Composable
private fun connectingBreath(): State<Float> {
    val transition = rememberInfiniteTransition(label = "aura-breath")
    return transition.animateFloat(
        initialValue = 0.7f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "aura-breath-value",
    )
}

/**
 * Light around the primary action: an orbiting arc while a connection is being made, and a single
 * ring of light that spreads through the capsule the moment it connects.
 */
@Composable
internal fun Modifier.primaryActionLight(connecting: Boolean, connected: Boolean): Modifier {
    val scheme = MaterialTheme.colorScheme
    val halo = remember { Animatable(0f) }
    val wasConnected = remember { booleanArrayOf(connected) }
    LaunchedEffect(connected) {
        val rising = connected && !wasConnected[0]
        wasConnected[0] = connected
        if (rising) {
            halo.snapTo(0f)
            halo.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
        }
    }
    val lit = animateFloatAsState(if (connected) 1f else 0f, tween(900, easing = FastOutSlowInEasing), label = "action-lit")
    val glow = weaveLiveTone()
    val orbitModifier = if (connecting) {
        val angle = connectingOrbit()
        Modifier.connectingActionOrbit(scheme.primary, angle)
    } else Modifier
    // The orbit wraps the disc's other effects, so it is still drawn last.
    return then(orbitModifier).drawWithCache {
        val radius = size.minDimension / 2f
        if (radius <= 0f) return@drawWithCache onDrawWithContent { drawContent() }
        val center = Offset(size.width / 2f, size.height / 2f)
        val poolRadius = radius * 1.75f
        val pool = Brush.radialGradient(
            0.45f to glow.copy(alpha = 0.30f), 1f to Color.Transparent,
            center = center, radius = poolRadius,
        )
        val haloRadius = radius * 1.25f
        val haloBrush = Brush.radialGradient(
            listOf(glow.copy(alpha = 0.32f), Color.Transparent),
            center = center, radius = haloRadius,
        )
        val ringWidth = 2.dp.toPx()
        onDrawWithContent {
            val l = lit.value
            if (l > 0f) drawCircle(pool, poolRadius, center, alpha = l)
            val h = halo.value
            if (connected && h > 0f && h < 1f) {
                // Scale a fixed shader about the disc centre; do not allocate a shader per frame.
                val expansion = 1f + 1.6f * h
                scale(expansion, pivot = center) {
                    drawCircle(haloBrush, haloRadius, center, alpha = 1f - h)
                }
                drawCircle(glow.copy(alpha = 0.55f * (1f - h)), radius * expansion, center,
                    style = Stroke(ringWidth * (1f - h * 0.6f)))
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

/** A pale, luminous version of a state color for washes of light: tinted air, never grey haze. */
private fun Color.auraTone(dark: Boolean): Color = adjustHsv { hsv ->
    hsv[1] = maxOf(hsv[1], 0.36f)
    hsv[2] = if (dark) maxOf(hsv[2], 0.80f) else 0.92f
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

/**
 * Where the home screen's light comes from: the action disc and the knot, in root coordinates,
 * and the one wave of light currently crossing the page. Positions are written during layout
 * and read only while drawing.
 */
@androidx.compose.runtime.Stable
internal class HomeLight {
    var overlay: Offset = Offset.Zero
    var action: Offset = Offset.Unspecified
    var knot: Offset = Offset.Unspecified
    internal val progress = Animatable(1f)
    internal var center: Offset = Offset.Unspecified
    internal var color: Color = Color.Transparent
    internal var strength: Float = 1f

    /** Sends one wave of light across the page from [from]; a new wave replaces the last. */
    suspend fun emit(from: Offset, color: Color, strength: Float, durationMs: Int) {
        if (!from.isSpecified) return
        center = from - overlay
        this.color = color
        this.strength = strength
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMs, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
    }
}

@Composable
internal fun rememberHomeLight(): HomeLight = remember { HomeLight() }

/** The tone a wave of light takes for a connection being made. */
@Composable
internal fun weaveReachTone(): Color {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.35f
    return remember(scheme.primary, dark) { scheme.primary.liftedTone(dark) }
}

/**
 * Waves of light that cross the whole page: one leaves the action disc when a connection starts,
 * and the knot sends the next one when the connection is tied. Each is a single finite pass.
 */
@Composable
internal fun LightWaves(light: HomeLight, state: ConnectionState, modifier: Modifier = Modifier) {
    val reach = weaveReachTone()
    val previous = remember { arrayOf(state) }
    LaunchedEffect(state) {
        val from = previous[0]
        previous[0] = state
        if (state == ConnectionState.CONNECTING && from != ConnectionState.CONNECTING) {
            light.emit(light.action, reach, 1f, 1250)
        }
    }
    Spacer(
        modifier = modifier
            .onGloballyPositioned { light.overlay = it.positionInRoot() }
            .drawWithCache {
                var lastCenter = Offset.Unspecified
                var far = 0f
                onDrawBehind {
                    if (!light.progress.isRunning) return@onDrawBehind
                    val p = light.progress.value
                    val c = light.center
                    if (p >= 1f || !c.isSpecified) return@onDrawBehind
                    if (c != lastCenter) {
                        lastCenter = c
                        far = farthestWaveCorner(c.x, c.y, size.width, size.height)
                    }
                    val r = (far * p).coerceAtLeast(1f)
                    val band = minOf(150.dp.toPx(), r)
                    val a = light.strength * (1f - p)
                    drawCircle(
                        brush = Brush.radialGradient(
                            0f to light.color.copy(alpha = 0.07f * a),
                            ((r - band) / r).coerceIn(0f, 0.999f) to light.color.copy(alpha = 0.05f * a),
                            ((r - band * 0.28f) / r).coerceIn(0f, 0.999f) to light.color.copy(alpha = 0.34f * a),
                            1f to Color.Transparent,
                            center = c,
                            radius = r,
                        ),
                        radius = r,
                        center = c,
                    )
                }
            },
    )
}
