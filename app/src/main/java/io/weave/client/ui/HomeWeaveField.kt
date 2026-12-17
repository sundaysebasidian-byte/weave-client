package io.weave.client.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private val WeaveEasing = CubicBezierEasing(0.45f, 0.05f, 0.3f, 1f)
private const val WEAVE_MS = 1700
private const val TAU = (2 * PI).toFloat()
private const val POINTS = 161
/** The most of the line, around its middle, that the loop is tied in. */
private const val LOOP_WINDOW = 0.3f

/** A hairline beside the main stroke: which side, how much ink and where its sway starts. */
private class Companion(val side: Float, val alpha: Float, val phase: Float)

private val Companions = listOf(
    Companion(side = -1f, alpha = 0.46f, phase = 0f),
    Companion(side = 1f, alpha = 0.34f, phase = 1.7f),
    Companion(side = -1.9f, alpha = 0.2f, phase = 3.1f),
)

/** 0 for an idle link, about 0.5 at 100 KB/s, 0.75 at 1 MB/s and 1 from 10 MB/s. */
private fun trafficLevel(bytesPerSecond: Long): Float =
    (log10(1f + bytesPerSecond.coerceAtLeast(0L) / 1024f) / 4f).coerceIn(0f, 1f)

private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

// The window's scale is observable: returning from Accessibility settings must
// stop (or resume) the custom frame clock without recreating this activity.
@Composable
internal fun homeMotionAllowed(): Boolean =
    (rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f

/**
 * The home screen's centrepiece: one calligraphic stroke in the palette's ink. At rest it lies
 * across the page with a few loose hairlines beside it. Connecting writes the stroke from left to
 * right and ties a single loop at its middle, where the line passes over itself; once connected a
 * short glint of the live colour travels along it, faster as traffic grows. A failed attempt stops
 * the stroke half written and lets its end drop.
 *
 * Continuous motion runs on infinite-animation frames, which stop with the page and are skipped
 * entirely when the system turns animations off. Everything moving is read in the draw phase, and
 * a frame reuses the same arrays and paths.
 */
@Composable
internal fun WeaveStrands(
    stage: WeaveStage,
    modifier: Modifier = Modifier,
    traffic: () -> Long = { 0L },
    onKnotTied: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val live = weaveLiveTone()
    val dark = scheme.background.luminance() < 0.35f
    val frayed = stage == WeaveStage.FRAYED
    val progress = animateFloatAsState(
        targetValue = when (stage) {
            WeaveStage.IDLE -> 0f
            WeaveStage.WEAVING, WeaveStage.WOVEN -> 1f
            WeaveStage.FRAYED -> FAILED_REVEAL
        },
        animationSpec = if (stage == WeaveStage.IDLE) tween(900, easing = FastOutSlowInEasing) else tween(WEAVE_MS, easing = WeaveEasing),
        label = "weave-progress",
    )
    val knotReady by remember(stage) { derivedStateOf { stage == WeaveStage.WOVEN && progress.value > 0.98f } }
    val tension = animateFloatAsState(
        when (stage) {
            WeaveStage.IDLE -> 0f
            WeaveStage.WEAVING -> 0.78f
            WeaveStage.WOVEN -> 1f
            WeaveStage.FRAYED -> 0.4f
        },
        tween(1400, easing = WeaveEasing),
        label = "weave-tension",
    )
    val speed = animateFloatAsState(
        when (stage) {
            WeaveStage.IDLE -> 0.35f
            WeaveStage.WEAVING -> 1.7f
            WeaveStage.WOVEN -> 1f
            WeaveStage.FRAYED -> 0f
        },
        tween(1600, easing = FastOutSlowInEasing),
        label = "weave-speed",
    )
    val fray = animateFloatAsState(if (frayed) 1f else 0f, tween(1100, easing = WeaveEasing), label = "weave-fray")
    val glow = animateFloatAsState(if (knotReady) 1f else 0f, tween(900, easing = FastOutSlowInEasing), label = "weave-glint")

    // The moment the loop is tied: a short pull on the thread and an elastic release.
    // Interrupting a pull (for example, a quick disconnect) must not freeze its partial tension.
    val pull = remember(knotReady) { Animatable(0f) }
    val tied by rememberUpdatedState(onKnotTied)
    val wasReady = remember { booleanArrayOf(knotReady) }
    LaunchedEffect(knotReady) {
        val rising = knotReady && !wasReady[0]
        wasReady[0] = knotReady
        if (!rising) return@LaunchedEffect
        tied()
        pull.animateTo(1f, tween(190, easing = FastOutSlowInEasing))
        pull.animateTo(0f, spring(dampingRatio = 0.3f, stiffness = 150f))
    }

    val clock = remember { mutableFloatStateOf(0f) }
    val boost = remember { mutableFloatStateOf(0f) }
    val currentTraffic by rememberUpdatedState(traffic)
    val currentStage by rememberUpdatedState(stage)
    val motion = homeMotionAllowed()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(motion, frayed, lifecycleOwner) {
        if (!motion) return@LaunchedEffect
        // A failed attempt only needs frames until its stroke has come to rest.
        val limit = if (frayed) 1.8f else Float.MAX_VALUE
        var elapsed = 0f
        // Throughput changes on a telemetry tick, not on every animation frame.
        var lastRate = 0L
        var target = 0f
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var last = 0L
            while (elapsed < limit) {
                withInfiniteAnimationFrameNanos { now ->
                    val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                    last = now
                    elapsed += dt
                    val rate = if (currentStage == WeaveStage.WOVEN) currentTraffic() else 0L
                    if (rate != lastRate) {
                        lastRate = rate
                        target = trafficLevel(rate)
                    }
                    boost.floatValue += (target - boost.floatValue) * (dt * 1.2f).coerceAtMost(1f)
                    clock.floatValue = advanceWeaveClock(clock.floatValue, dt * (speed.value + boost.floatValue * 1.4f))
                }
            }
        }
    }

    val ink = animateColorAsState(
        if (frayed) scheme.onSurfaceVariant.copy(alpha = 0.5f) else scheme.primary,
        WeaveMotion.standard(), label = "weave-ink",
    ).value
    val warp = scheme.onSurface.copy(alpha = 0.035f)
    val ground = scheme.background
    val glint = if (dark) live else lerp(live, Color.White, 0.25f)
    val weaving = stage != WeaveStage.IDLE
    // The sample grid survives palette/size changes. Each page owns its own draw buffers.
    val stroke = remember { OneStroke(POINTS) }
    val sway = remember { StrandWave(POINTS, 1.3f) }

    Spacer(
        modifier = modifier
            .clearAndSetSemantics {}
            .drawWithCache {
                val w = size.width
                val h = size.height
                val cy = h / 2f
                val x0 = w * 0.06f
                val x1 = w * 0.94f
                val gridStep = 18.dp.toPx()
                val warpPath = Path().apply {
                    var x = gridStep / 2f
                    while (x < w) {
                        moveTo(x, 0f)
                        lineTo(x, h)
                        x += gridStep
                    }
                }
                val warpBrush = Brush.verticalGradient(
                    0f to Color.Transparent, 0.3f to warp, 0.7f to warp, 1f to Color.Transparent,
                )
                val hairline = Stroke(1f)
                val companionStroke = Stroke(0.6.dp.toPx(), cap = StrokeCap.Round)
                val companionBrushes = Companions.map { c ->
                    Brush.horizontalGradient(
                        0f to ink.copy(alpha = 0f), 0.18f to ink.copy(alpha = ink.alpha * c.alpha),
                        0.82f to ink.copy(alpha = ink.alpha * c.alpha), 1f to ink.copy(alpha = 0f),
                        startX = x0, endX = x1,
                    )
                }
                val maxWidth = 2.3.dp.toPx()
                val minWidth = 0.25.dp.toPx()
                val maxRadius = min(h * 0.24f, 54.dp.toPx())
                // The loop spans about two radii of the line on any width, so it keeps its shape.
                val window = min(LOOP_WINDOW, 2f * maxRadius / (x1 - x0).coerceAtLeast(1f))
                val driftHeight = 5.dp.toPx()
                val spreadMax = 11.dp.toPx()
                val spreadAt = FloatArray(POINTS) { i ->
                    val edge = abs(i.toFloat() / (POINTS - 1) - 0.5f) - window / 2f
                    if (edge < 0f) -1f else spreadMax * smoothstep(0f, 0.25f, edge)
                }
                val gap = 1.4.dp.toPx()
                val glintExtra = 0.6.dp.toPx()
                val rx = FloatArray(POINTS)
                val ry = FloatArray(POINTS)
                val body = Path()
                val companionPath = Path()

                // The stroke as a filled outline, so its width can swell and taper along the line.
                fun outline(i0: Int, i1: Int, extra: Float, drawn: Int): Path {
                    body.rewind()
                    for (i in i0..i1) {
                        val a = maxOf(0, i - 1)
                        val b = min(drawn - 1, i + 1)
                        var nx = -(stroke.y[b] - stroke.y[a])
                        var ny = stroke.x[b] - stroke.x[a]
                        val m = sqrt(nx * nx + ny * ny).takeIf { it > 0f } ?: 1f
                        nx /= m
                        ny /= m
                        val half = stroke.width[i] / 2f + extra
                        val lx = stroke.x[i] + nx * half
                        val ly = stroke.y[i] + ny * half
                        if (i == i0) body.moveTo(lx, ly) else body.lineTo(lx, ly)
                        rx[i] = stroke.x[i] - nx * half
                        ry[i] = stroke.y[i] - ny * half
                    }
                    for (i in i1 downTo i0) body.lineTo(rx[i], ry[i])
                    body.close()
                    return body
                }

                onDrawBehind {
                    val t = clock.floatValue
                    val ten = tension.value
                    val reveal = progress.value
                    val fr = fray.value
                    val radius = maxRadius * ten * (1f + 0.025f * sin(TAU * t / 10f)) * (1f - 0.2f * pull.value)
                    // The loop grows upward; lowering the thread keeps the drawing centred.
                    val base = cy + 0.62f * radius
                    val writing = weaving && reveal < 0.995f
                    val drawn = stroke.visiblePoints(reveal, writing)
                    stroke.shape(
                        x0, x1, base, radius, window,
                        drift = driftHeight * (1f - 0.8f * ten), driftPhase = -TAU * 0.06f * t,
                        sag = fr * h * 0.22f, drawn = drawn,
                    )
                    drawPath(warpPath, warpBrush, style = hairline)

                    stroke.taper(drawn, maxWidth, minWidth)

                    // Hairlines beside the stroke gather into it before the loop.
                    val amount = if (writing) reveal else 1f
                    Companions.forEachIndexed { index, c ->
                        sway.shift(TAU * 0.07f * t + c.phase)
                        companionPath.rewind()
                        var open = false
                        for (i in 0 until drawn) {
                            if (spreadAt[i] < 0f) {
                                open = false
                                continue
                            }
                            val spread = spreadAt[i] * amount *
                                (1f + 0.35f * sway.value(i))
                            val y = stroke.y[i] + c.side * spread
                            if (open) companionPath.lineTo(stroke.x[i], y) else companionPath.moveTo(stroke.x[i], y)
                            open = true
                        }
                        drawPath(companionPath, companionBrushes[index], style = companionStroke)
                    }

                    drawPath(outline(0, drawn - 1, 0f, drawn), ink)

                    // Where the loop crosses itself the second pass goes over the first.
                    val crossing = if (ten > 0.5f && fr == 0f) OneStroke.crossing((x1 - x0) * window, radius) else null
                    if (crossing != null) {
                        val j = (((0.5f - window / 2f) + window * (1f - crossing)) * (POINTS - 1)).roundToInt()
                        if (j + 4 < drawn) {
                            drawPath(outline(j - 4, j + 4, gap, drawn), ground)
                            drawPath(outline(j - 4, j + 4, 0f, drawn), ink)
                        }
                    }

                    val g = glow.value
                    if (g > 0.01f && !writing) {
                        val position = (t * 0.12f) % 1.5f - 0.25f
                        if (position < -0.09f || position > 1.09f) return@onDrawBehind
                        val total = stroke.measure(drawn)
                        if (total <= 0f) return@onDrawBehind
                        val centre = position * total
                        val half = total * 0.09f
                        for (i in 1 until drawn) {
                            val d = abs(stroke.length[i] - centre)
                            if (d > half) continue
                            val fade = cos(PI.toFloat() / 2f * d / half)
                            drawLine(
                                glint.copy(alpha = g * fade * fade),
                                Offset(stroke.x[i - 1], stroke.y[i - 1]), Offset(stroke.x[i], stroke.y[i]),
                                strokeWidth = stroke.width[i] * 1.5f + glintExtra,
                            )
                        }
                    }
                }
            },
    )
}
