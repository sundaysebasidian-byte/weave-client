package io.weave.client.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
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
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.weave.client.domain.RoutingMode
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin

private val WeaveEasing = CubicBezierEasing(0.45f, 0.05f, 0.3f, 1f)
private const val WEAVE_MS = 1700
private const val TAU = (2 * PI).toFloat()

/** A thread in the background: further threads are thinner, fainter and drift more slowly. */
private class GhostThread(
    val cycles: Float,
    val amplitude: Float,
    val speed: Float,
    val phase: Float,
    val alpha: Float,
    val width: Dp,
    val live: Boolean,
)

private val GhostThreads = listOf(
    GhostThread(cycles = 0.8f, amplitude = 0.9f, speed = 0.05f, phase = 2.1f, alpha = 0.12f, width = 1.4.dp, live = false),
    GhostThread(cycles = 1.5f, amplitude = 0.62f, speed = 0.09f, phase = 0.7f, alpha = 0.2f, width = 1.dp, live = false),
    GhostThread(cycles = 2.4f, amplitude = 0.4f, speed = 0.15f, phase = 4.0f, alpha = 0.18f, width = 0.8.dp, live = true),
)

/** 0 for an idle link, about 0.5 at 100 KB/s, 0.75 at 1 MB/s and 1 from 10 MB/s. */
private fun trafficLevel(bytesPerSecond: Long): Float =
    (log10(1f + bytesPerSecond.coerceAtLeast(0L) / 1024f) / 4f).coerceIn(0f, 1f)

// The window's scale is observable: returning from Accessibility settings must
// stop (or resume) the custom frame clock without recreating this activity.
@Composable
internal fun homeMotionAllowed(): Boolean =
    (rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f

/**
 * The home screen's centrepiece. Loose threads drift while the app is idle; a connection weaves
 * the two main threads across the page, pulls them taut into a knot at the centre and lets them
 * spring back, and an established link keeps them moving, faster as traffic grows.
 * A failed attempt drops the threads' ends and stops the motion. The main threads always cross at
 * the knot: the travelling ripple is shared by both, so it never moves a crossing.
 *
 * Continuous motion runs on infinite-animation frames, which stop with the page and are skipped
 * entirely when the system turns animations off. Everything moving is read in the draw phase.
 */
@Composable
internal fun WeaveStrands(
    stage: WeaveStage,
    mode: RoutingMode,
    modifier: Modifier = Modifier,
    traffic: () -> Long = { 0L },
    onKnotTied: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val live = weaveLiveTone()
    val frayed = stage == WeaveStage.FRAYED
    val progress = animateFloatAsState(
        targetValue = when (stage) {
            WeaveStage.IDLE -> 0f
            WeaveStage.WEAVING, WeaveStage.WOVEN -> 1f
            WeaveStage.FRAYED -> 0.48f
        },
        animationSpec = if (stage == WeaveStage.IDLE) tween(900, easing = FastOutSlowInEasing) else tween(WEAVE_MS, easing = WeaveEasing),
        label = "weave-progress",
    )
    val knotReady by remember(stage) { derivedStateOf { stage == WeaveStage.WOVEN && progress.value > 0.98f } }
    val knot = animateFloatAsState(if (knotReady) 1f else 0f, WeaveMotion.quick(), label = "weave-knot")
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

    // The moment the knot is tied: a sharp pull, an elastic release and a burst of light.
    val pull = remember { Animatable(0f) }
    val flash = remember { Animatable(1f) }
    val tied by rememberUpdatedState(onKnotTied)
    val wasReady = remember { booleanArrayOf(knotReady) }
    LaunchedEffect(knotReady) {
        val rising = knotReady && !wasReady[0]
        wasReady[0] = knotReady
        if (!knotReady) {
            // Cancellation stops an Animatable exactly where it is. A quick disconnect
            // must not leave the resting threads squeezed or the next stage half-lit.
            pull.snapTo(0f)
            flash.snapTo(1f)
        }
        if (!rising) return@LaunchedEffect
        tied()
        launch {
            flash.snapTo(0f)
            flash.animateTo(1f, tween(1300, easing = LinearOutSlowInEasing))
        }
        pull.animateTo(1f, tween(190, easing = FastOutSlowInEasing))
        pull.animateTo(0f, spring(dampingRatio = 0.3f, stiffness = 150f))
    }

    val clock = remember { mutableFloatStateOf(0f) }
    val boost = remember { mutableFloatStateOf(0f) }
    val currentTraffic by rememberUpdatedState(traffic)
    val currentStage by rememberUpdatedState(stage)
    val motion = homeMotionAllowed()
    val lifecycleOwner = LocalLifecycleOwner.current
    val window = LocalWindowInfo.current
    LaunchedEffect(motion, frayed, lifecycleOwner, window) {
        if (!motion) return@LaunchedEffect
        // A failed attempt only needs frames until its threads have come to rest.
        val limit = if (frayed) 1.8f else Float.MAX_VALUE
        var elapsed = 0f
        // Throughput changes on a telemetry tick, not on every animation frame.
        var lastRate = 0L
        var target = 0f
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // The host activity can stay RESUMED beneath an in-app dialog. Stop scheduling
            // decorative frames until this window takes focus again; preserve the weave phase.
            snapshotFlow { window.isWindowFocused }.collectLatest { focused ->
                if (!focused) return@collectLatest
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
    }

    val strandA = animateColorAsState(
        if (frayed) scheme.onSurfaceVariant.copy(alpha = 0.5f) else scheme.primary.copy(alpha = 0.86f),
        WeaveMotion.standard(), label = "weave-a",
    )
    val strandB = animateColorAsState(
        when {
            frayed -> scheme.onSurfaceVariant.copy(alpha = 0.32f)
            stage == WeaveStage.WOVEN -> live.copy(alpha = 0.92f)
            else -> scheme.secondary.copy(alpha = 0.6f)
        },
        tween(700), label = "weave-b",
    )
    val ghostInk = scheme.primary
    val warp = scheme.onSurface.copy(alpha = 0.055f)
    val knotColor = scheme.primary
    val ground = scheme.background
    val weaving = stage == WeaveStage.WEAVING

    Spacer(
        modifier = modifier
            .clearAndSetSemantics {}
            .drawWithCache {
                if (size.width <= 0f || size.height <= 0f) return@drawWithCache onDrawBehind {}
                val w = size.width
                val h = size.height
                val cy = h / 2f
                val ampMain = min(h * 0.32f, w * 0.2f)
                val step = 4.dp.toPx()
                val gridStep = 13.dp.toPx()
                val warpPath = Path().apply {
                    var x = gridStep / 2f
                    while (x < w) {
                        moveTo(x, 0f)
                        lineTo(x, h)
                        x += gridStep
                    }
                }
                val warpBrush = Brush.verticalGradient(
                    0f to Color.Transparent, 0.22f to warp, 0.78f to warp, 1f to Color.Transparent,
                )
                val hairline = Stroke(1f)
                val strokeA = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val strokeB = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val glowA = Stroke(11.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val glowB = Stroke(8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val ghostStrokes = GhostThreads.map { Stroke(it.width.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) }
                val pathA = Path()
                val pathB = Path()
                val ghostPath = Path()
                val brushes = HashMap<Color, Brush>(8)
                fun fadeOf(color: Color): Brush = brushes.getOrPut(color) {
                    if (brushes.size > 24) brushes.clear()
                    Brush.horizontalGradient(
                        0f to color.copy(alpha = 0f), 0.14f to color, 0.86f to color, 1f to color.copy(alpha = 0f),
                    )
                }
                val threads = HashMap<Long, Brush>(4)
                fun threadOf(color: Color, accent: Color): Brush = threads.getOrPut(color.value.toLong() xor (accent.value.toLong() shl 1)) {
                    if (threads.size > 12) threads.clear()
                    Brush.horizontalGradient(
                        0f to color.copy(alpha = 0f),
                        0.14f to color,
                        0.5f to androidx.compose.ui.graphics.lerp(color, accent.copy(alpha = color.alpha), 0.5f),
                        0.86f to color,
                        1f to color.copy(alpha = 0f),
                    )
                }
                val segment = Path()
                val gap = Stroke(2.6.dp.toPx() + 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val crossingHalf = 9.dp.toPx()
                val start = -w * 0.03f
                // Sample coordinates stay fixed through every animation frame; only phase changes.
                val ghostBases = GhostThreads.map { GhostWaveBasis(start, w - start, step, TAU * it.cycles / w) }
                val span = w * 1.06f
                val k = TAU * 2f / w
                val regularWaves = fixedStrandWaves(start, start + span, step, k)
                val centre = Offset(w / 2f, cy)
                val bloomRadius = 34.dp.toPx()
                // Animate radius by transforming a fixed shader, not creating one every frame.
                val bloomBrush = Brush.radialGradient(listOf(live.copy(alpha = 1f), Color.Transparent), centre, bloomRadius)
                onDrawBehind {
                    val t = clock.floatValue
                    val ten = tension.value
                    val fr = fray.value
                    // Pulled taut the threads close toward the line; the release overshoots outward.
                    val squeeze = 1f - 0.7f * pull.value
                    val burst = 1f - flash.value
                    drawPath(warpPath, warpBrush, style = hairline)

                    GhostThreads.forEachIndexed { index, g ->
                        val amp = ampMain * g.amplitude * (0.34f + 0.66f * ten) * squeeze
                        val basis = ghostBases[index]
                        val phase = g.phase - TAU * g.speed * t
                        val sinPhase = sin(phase)
                        val cosPhase = kotlin.math.cos(phase)
                        ghostPath.rewind()
                        var x = start
                        ghostPath.moveTo(x, cy + amp * basis.sample(0, sinPhase, cosPhase))
                        for (i in 1 until basis.size()) {
                            x += step
                            ghostPath.lineTo(x, cy + amp * basis.sample(i, sinPhase, cosPhase))
                        }
                        // Idle, the loose threads are the whole picture, so they carry more ink.
                        val alpha = g.alpha * (1.7f - 0.7f * ten) * (1f - 0.6f * fr)
                        drawPath(ghostPath, fadeOf(if (g.live) live else ghostInk), alpha = alpha, style = ghostStrokes[index])
                    }

                    val reveal = progress.value
                    val end = start + span * reveal
                    val amp = ampMain * (0.12f + 0.88f * ten) * squeeze
                    val rippleK = TAU * 3f / w
                    val ripplePhase = -TAU * 0.42f * t
                    val ripple = amp * 0.12f
                    val drop = w * 0.16f
                    if (reveal > 0.001f) {
                        pathA.rewind()
                        pathB.rewind()
                        val tipY = writePairedWeaveStrands(
                            start, end, step, cy, amp, k, ripple, rippleK, ripplePhase, drop, fr * h * 0.22f, regularWaves,
                        ) { first, x, a, b ->
                            if (first) {
                                pathA.moveTo(x, a)
                                pathB.moveTo(x, b)
                            } else {
                                pathA.lineTo(x, a)
                                pathB.lineTo(x, b)
                            }
                        }
                        val colorA = strandA.value
                        val colorB = strandB.value
                        val glow = if (fr > 0.5f) 0f else 0.14f + 0.3f * burst
                        if (glow > 0f) {
                            drawPath(pathB, fadeOf(colorB), alpha = glow * 0.8f, style = glowB)
                            drawPath(pathA, fadeOf(colorA), alpha = glow, style = glowA)
                        }
                        val brushA = if (fr > 0f) fadeOf(colorA) else threadOf(colorA, live)
                        drawPath(pathB, fadeOf(colorB), style = strokeB)
                        drawPath(pathA, brushA, style = strokeA)
                        // A weave, not a chart: the threads take turns going over each other. A
                        // passes over at the first crossing; B comes back over at the third.
                        val cross = w * 0.75f
                        if (fr <= 0f && end > cross + crossingHalf) {
                            // This crossing is visible only when the strands have no fray.
                            fun crossingY(x: Float) = cy + amp * sin(k * x) + ripple * sin(rippleK * x + ripplePhase)
                            segment.rewind()
                            var sx = cross - crossingHalf
                            segment.moveTo(sx, crossingY(sx))
                            while (sx < cross + crossingHalf) {
                                sx = min(sx + step / 2f, cross + crossingHalf)
                                segment.lineTo(sx, crossingY(sx))
                            }
                            drawPath(segment, ground.copy(alpha = 0.92f), style = gap)
                            drawPath(segment, colorB, style = strokeB)
                        }
                        if (weaving && reveal < 0.995f) {
                            // The shuttle carrying the thread across.
                            val tip = Offset(end, tipY)
                            drawCircle(knotColor.copy(alpha = 0.12f), 16.dp.toPx(), tip)
                            drawCircle(knotColor.copy(alpha = 0.28f), 8.dp.toPx(), tip)
                            drawCircle(knotColor, 3.6.dp.toPx(), tip)
                        }
                    }

                    val kn = knot.value
                    if (kn > 0.001f) {
                        val expansion = kn * (1f + 1.6f * burst)
                        scale(expansion, pivot = centre) {
                            drawCircle(bloomBrush, radius = bloomRadius, center = centre, alpha = (0.24f + 0.42f * burst) * kn)
                        }
                        if (burst > 0f) {
                            val ring = 12.dp.toPx() + 160.dp.toPx() * flash.value
                            drawCircle(live.copy(alpha = 0.6f * burst), ring, centre, style = Stroke(0.6.dp.toPx() + 2.2.dp.toPx() * burst))
                        }
                        drawModeKnot(centre, mode, kn, knotColor, ground)
                    }
                }
            },
    )
}
