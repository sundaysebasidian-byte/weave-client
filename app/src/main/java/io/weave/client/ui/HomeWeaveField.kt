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
import androidx.compose.ui.graphics.PathEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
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
private const val GLINT_WASHES = 12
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

/** Just under two display frames at 60 Hz (30 fps) and one (60 fps); each wait ends on the next frame. */
private const val IDLE_FRAME_GAP_MS = 26L
private const val WOVEN_FRAME_GAP_MS = 10L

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
 * What the app knows about the path, as the line shows it: dashed until something has been
 * measured, level when it is quick, rippled when it is slow and red when nothing came back.
 */
internal data class LinkLook(
    val measured: Boolean = false,
    val checking: Boolean = false,
    /** 0 for a quick path, 1 for a barely usable one. */
    val roughness: Float = 0f,
    val broken: Boolean = false,
) {
    companion object {
        private const val QUICK_MS = 150f
        private const val SLOW_MS = 800f

        fun of(verified: Boolean, checking: Boolean, failed: Boolean, latencyMs: Int?): LinkLook = when {
            checking -> LinkLook(checking = true)
            failed -> LinkLook(measured = true, roughness = 1f, broken = true)
            !verified && latencyMs == null -> LinkLook()
            else -> {
                val rough = (((latencyMs ?: 0) - QUICK_MS) / (SLOW_MS - QUICK_MS)).coerceIn(0f, 1f)
                LinkLook(measured = true, roughness = rough, broken = rough == 1f)
            }
        }
    }
}

/**
 * The home screen's centrepiece: one calligraphic stroke in the palette's ink. At rest it lies
 * across the page with a few loose hairlines beside it. Connecting writes the stroke from left to
 * right and ties a single loop at its middle, where the line passes over itself; once connected a
 * short glint of the live colour travels along it, faster as traffic grows. A failed attempt stops
 * the stroke half written and lets its end drop.
 *
 * Continuous motion runs on infinite-animation frames, which stop with the page and are skipped
 * entirely when the system turns animations off or a full-screen tool covers the page. Everything
 * moving is read in the draw phase, and a frame reuses the same arrays and paths.
 */
@Composable
internal fun WeaveStrands(
    stage: WeaveStage,
    modifier: Modifier = Modifier,
    traffic: () -> Long = { 0L },
    onKnotTied: () -> Unit = {},
    link: LinkLook = LinkLook(measured = true),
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
    val untested = stage == WeaveStage.WOVEN && !link.measured
    val dashes = animateFloatAsState(if (untested) 1f else 0f, tween(700, easing = FastOutSlowInEasing), label = "weave-dashes")
    val marching by rememberUpdatedState(untested && link.checking)
    val rough = animateFloatAsState(
        if (stage == WeaveStage.WOVEN) link.roughness else 0f, tween(1100, easing = WeaveEasing), label = "weave-ripple",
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
    val covered = CoveredPage.covered
    LaunchedEffect(motion, frayed, covered, lifecycleOwner) {
        if (!motion || covered) return@LaunchedEffect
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
                    val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.1f)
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
                // At rest the thread moves a few pixels a second and the glint is a soft wash, so a
                // fast display need not redraw them at its full rate. Transitions still do.
                when (currentStage) {
                    WeaveStage.IDLE -> if (tension.value == 0f) delay(IDLE_FRAME_GAP_MS)
                    WeaveStage.WOVEN -> if (tension.value == 1f) delay(WOVEN_FRAME_GAP_MS)
                    else -> Unit
                }
            }
        }
    }

    val ink = animateColorAsState(
        when {
            frayed -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
            stage == WeaveStage.WOVEN && link.broken -> scheme.error
            else -> scheme.primary
        },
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
                val warpEnds = buildList {
                    var x = gridStep / 2f
                    while (x < w) {
                        add(Offset(x, 0f))
                        add(Offset(x, h))
                        x += gridStep
                    }
                }
                val warpBrush = Brush.verticalGradient(
                    0f to Color.Transparent, 0.3f to warp, 0.7f to warp, 1f to Color.Transparent,
                )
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
                val rippleHeight = 9.dp.toPx()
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
                val dashPath = Path()
                val dashOn = 5.dp.toPx()
                val dashOff = 7.dp.toPx()
                fun dashStroke(phase: Float) = Stroke(
                    maxWidth * 0.8f, cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashOn, dashOff), phase),
                )
                val stillDashes = dashStroke(0f)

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

                // The glint is the stroke itself, swelling over [half] either side of [centre]. Nested
                // washes of one shape build up its light, so it has no segments and no seams.
                fun DrawScope.drawGlint(centre: Float, half: Float, total: Float, drawn: Int, strength: Float) {
                    var below = 0f
                    for (wash in 0 until GLINT_WASHES) {
                        val reach = 1f - (wash + 0.5f) / GLINT_WASHES
                        val light = cos(PI.toFloat() / 2f * reach).let { it * it }
                        val from = (centre - half * reach).coerceAtLeast(0f)
                        val to = (centre + half * reach).coerceAtMost(total)
                        val alpha = 1f - (1f - light) / (1f - below)
                        below = light
                        if (to <= from) continue
                        body.rewind()
                        var count = 0
                        fun edge(i: Int, f: Float) {
                            val x = stroke.x[i] + (stroke.x[i + 1] - stroke.x[i]) * f
                            val y = stroke.y[i] + (stroke.y[i + 1] - stroke.y[i]) * f
                            val along = stroke.length[i] + (stroke.length[i + 1] - stroke.length[i]) * f
                            // Normals follow the neighbouring points, so the edge bends with the line.
                            val a = maxOf(0, if (f > 0f) i else i - 1)
                            val b = i + 1
                            var nx = -(stroke.y[b] - stroke.y[a])
                            var ny = stroke.x[b] - stroke.x[a]
                            val m = sqrt(nx * nx + ny * ny).takeIf { it > 0f } ?: 1f
                            nx /= m
                            ny /= m
                            val fade = cos(PI.toFloat() / 2f * (abs(along - centre) / half).coerceAtMost(1f))
                            val r = stroke.width[i] * (0.5f + 0.25f * fade) + glintExtra / 2f * fade
                            if (count == 0) body.moveTo(x + nx * r, y + ny * r) else body.lineTo(x + nx * r, y + ny * r)
                            rx[count] = x - nx * r
                            ry[count] = y - ny * r
                            count++
                        }
                        var i = 0
                        while (i < drawn - 2 && stroke.length[i + 1] <= from) i++
                        edge(i, stroke.fractionAt(i, from))
                        while (i < drawn - 2 && stroke.length[i + 1] < to) edge(++i, 0f)
                        edge(i, stroke.fractionAt(i, to))
                        for (k in count - 1 downTo 0) body.lineTo(rx[k], ry[k])
                        body.close()
                        drawPath(body, glint, alpha = strength * alpha)
                    }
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
                        ripple = rough.value * rippleHeight, ripplePhase = -TAU * 0.4f * t,
                    )
                    drawPoints(warpEnds, PointMode.Lines, warpBrush, strokeWidth = 1f)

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

                    // An untested path is the same line, dashed; the dashes run while it is checked.
                    val dash = dashes.value
                    if (dash > 0.01f) {
                        dashPath.rewind()
                        dashPath.moveTo(stroke.x[0], stroke.y[0])
                        for (i in 1 until drawn) dashPath.lineTo(stroke.x[i], stroke.y[i])
                        val style = if (marching) dashStroke(-(dashOn + dashOff) * 3f * t) else stillDashes
                        drawPath(dashPath, ink, alpha = dash, style = style)
                    }
                    if (dash < 0.99f) drawPath(outline(0, drawn - 1, 0f, drawn), ink, alpha = 1f - dash)

                    val g = glow.value * (1f - dash)
                    val position = (t * 0.12f) % 1.5f - 0.25f
                    val total = if (g > 0.01f && !writing && position in -0.09f..1.09f) stroke.measure(drawn) else 0f
                    val centre = position * total
                    // On its first pass the glint goes under the crossing, on its second over it.
                    val under = total > 0f && centre < stroke.length[(POINTS - 1) / 2]
                    if (under) drawGlint(centre, total * 0.09f, total, drawn, g)

                    // Where the loop crosses itself the second pass goes over the first.
                    val crossing = if (ten > 0.5f && fr == 0f && dash < 0.01f) OneStroke.crossing((x1 - x0) * window, radius) else null
                    if (crossing != null) {
                        val j = (((0.5f - window / 2f) + window * (1f - crossing)) * (POINTS - 1)).roundToInt()
                        if (j + 4 < drawn) {
                            // The gap stays close to the crossing and the line overlaps its ends, so
                            // neither the ground colour nor a joint shows along the stroke.
                            drawPath(outline(j - 2, j + 2, gap, drawn), ground)
                            drawPath(outline(j - 4, j + 4, 0f, drawn), ink)
                        }
                    }
                    if (total > 0f && !under) drawGlint(centre, total * 0.09f, total, drawn, g)
                }
            },
    )
}

/** How far [along] lies between sample [i] and the next one. */
private fun OneStroke.fractionAt(i: Int, along: Float): Float {
    val span = length[i + 1] - length[i]
    return if (span > 0f) ((along - length[i]) / span).coerceIn(0f, 1f) else 0f
}
