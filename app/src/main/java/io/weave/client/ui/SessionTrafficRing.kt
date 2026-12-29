package io.weave.client.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text as MaterialText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.weave.client.domain.SessionTraffic
import io.weave.client.domain.TrafficFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Preserve the existing headline size. Longer translations use the header action instead. */
@Composable
internal fun trafficRingDiameter(width: Dp): Dp {
    val density = LocalDensity.current
    if (density.fontScale > 1.25f) return 0.dp
    val measure = rememberTextMeasurer()
    val copy = rememberAppOwnedCopy()
    val headline = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Medium)
    val detail = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium)
    val needed = remember(measure, density, copy, headline, detail) {
        val titleWidth = measure.measure(copy(HeroHeadline.CONNECTED.source), headline, softWrap = false).size.width
        val widestStatus = listOf(
            HeroDetail.REACHABILITY_UNCHECKED, HeroDetail.EXIT_VERIFIED,
            HeroDetail.WAITING_NETWORK, HeroDetail.RECOVERING,
        ).maxOf { measure.measure(copy(it.source), detail, softWrap = false).size.width }
        with(density) { maxOf(titleWidth.toDp(), widestStatus.toDp() + 26.dp) }
    }
    val available = width - 60.dp - needed
    return if (available >= 92.dp) minOf(100.dp, available) else 0.dp
}

@Composable
private fun trafficReading(bytes: Long): String {
    val tag = LocalReleasedAppCopy.current?.renderer?.languageTag
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val symbols = remember(tag) { tag?.let { DecimalFormatSymbols.getInstance(Locale.forLanguageTag(it)) } }
    return remember(bytes, symbols, rtl) {
        ReleaseMeasurementText.reading(TrafficFormat.bytes(bytes), symbols, rtl)
    }
}

@Composable
internal fun TrafficButton(traffic: SessionTraffic, diameter: Dp, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val total = trafficReading(traffic.totalBytes)
    val label = rememberAppOwnedCopy()("本次总流量")
    // One ink for both directions, as on the stroke: download is the heavy part of the circle and
    // upload the fine part. The live colour is only the glint that follows new traffic.
    val download = MaterialTheme.colorScheme.primary
    val upload = download.copy(alpha = download.alpha * 0.55f)
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.35f
    val glint = weaveLiveTone().let { if (dark) it else lerp(it, Color.White, 0.2f) }
    val motion = homeMotionAllowed()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase = remember { mutableFloatStateOf(0f) }
    val pulse = remember { mutableFloatStateOf(0f) }
    val sample by rememberUpdatedState(traffic)
    // Observe actual counter progress, not UI time. There are no frame requests while idle,
    // backgrounded, off-page or reduced-motion; the first resumed sample establishes a baseline.
    LaunchedEffect(motion, lifecycle) {
        phase.floatValue = 0f
        pulse.floatValue = 0f
        if (!motion) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val ink = SessionInkMotion()
            var frames: Job? = null
            try {
                snapshotFlow { sample }.collect { counters ->
                    if (!ink.observe(counters.uploadedBytes, counters.downloadedBytes)) {
                        frames?.cancel()
                        frames = null
                        phase.floatValue = 0f
                        pulse.floatValue = 0f
                    } else if (frames?.isActive != true) {
                        // One finite child clock. More samples update its envelope without restarting
                        // the time base, so a busy run cannot starve its own drawing.
                        frames = launch {
                            var last = withFrameNanos { it }
                            while (ink.active) {
                                withFrameNanos { now ->
                                    ink.advance(((now - last) / 1e9f).coerceIn(0f, 0.24f))
                                    last = now
                                    phase.floatValue = ink.progress
                                    pulse.floatValue = ink.strength
                                }
                            }
                        }
                    }
                }
            } finally {
                phase.floatValue = 0f
                pulse.floatValue = 0f
            }
        }
    }
    Box(
        modifier.size(diameter).testTag("home-session-total")
            .pressScale(interaction, 0.94f)
            .clip(CircleShape)
            .then(if (LocalMonetPainting.current != null) Modifier.background(MaterialTheme.colorScheme.surface) else Modifier)
            .semantics { contentDescription = "$label $total" }
            .clickable(interaction, WeaveIndication, role = Role.Button) { expanded = true },
    ) {
        Box(Modifier.clearAndSetSemantics {}) {
            TrafficRing(traffic.downloadShare, total, diameter, download, upload, glint,
                phase = { if (expanded) 0f else phase.floatValue },
                pulse = { if (expanded) 0f else pulse.floatValue }, motion = motion)
        }
    }
    if (expanded) {
        val close = { expanded = false }
        val share = traffic.downloadShare
        var focus by remember(share == null) { mutableStateOf<Direction?>(null) }
        val toggle: (Direction) -> Unit = { focus = if (focus == it) null else it }
        WeaveDialog(
            onDismissRequest = close,
            confirmButton = {},
            text = {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("session-breakdown"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        MaterialText(
                            label, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif,
                        )
                        IconButton(onClick = close) {
                            Icon(Icons.Rounded.Close, rememberAppOwnedCopy()("关闭"), modifier = Modifier.size(20.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TrafficRing(share, total, minOf(maxWidth, 190.dp), download, upload, glint,
                            phase = { phase.floatValue }, pulse = { pulse.floatValue }, motion = motion, focus = focus)
                    }
                    Spacer(Modifier.height(20.dp))
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(WeaveUiTokens.radiusLarge))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)).padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        DirectionAmount(
                            Direction.DOWN, traffic.downloadedBytes, download, focus, toggle,
                            Modifier.weight(1f), enabled = share != null,
                        )
                        DirectionAmount(
                            Direction.UP, traffic.uploadedBytes, upload, focus, toggle,
                            Modifier.weight(1f), enabled = share != null,
                        )
                    }
                }
            },
        )
    }
}

private enum class Direction(val label: String) { DOWN("下载"), UP("上传") }

@Composable
private fun DirectionAmount(
    direction: Direction,
    bytes: Long,
    ink: Color,
    focus: Direction?,
    onSelect: (Direction) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
) {
    val selected = direction == focus
    Column(
        modifier.heightIn(min = WeaveUiTokens.minTouchTarget).clip(RoundedCornerShape(WeaveUiTokens.radiusMedium))
            .background(ink.copy(alpha = if (selected) 0.14f else 0f))
            .selectable(selected, enabled = enabled, role = Role.Button) { onSelect(direction) }
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).background(ink, CircleShape))
            Text(direction.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(4.dp))
        MaterialText(
            trafficReading(bytes), style = MaterialTheme.typography.titleMedium.merge(TabularNumbers),
            color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center,
        )
    }
}

private const val ENSO_POINTS = 181
/** The circle is left open by this share, as a brush lifts before it closes. */
private const val ENSO_SWEEP = 0.92f

@Composable
private fun TrafficRing(
    share: Float?,
    total: String,
    diameter: Dp,
    download: Color,
    upload: Color,
    glint: Color,
    phase: () -> Float,
    pulse: () -> Float,
    motion: Boolean,
    focus: Direction? = null,
) {
    val empty = share == null
    val drawnShare = visibleRingShare(share)
    val progress = key(empty, motion) {
        if (motion) animateFloatAsState(drawnShare, tween(480), label = "download-share")
        else rememberUpdatedState(drawnShare)
    }
    val targetDownAlpha = if (focus == Direction.UP) 0.16f else 1f
    val targetUpAlpha = if (focus == Direction.DOWN) 0.16f else 1f
    val downAlpha = if (motion) animateFloatAsState(targetDownAlpha, label = "down-emphasis") else rememberUpdatedState(targetDownAlpha)
    val upAlpha = if (motion) animateFloatAsState(targetUpAlpha, label = "up-emphasis") else rememberUpdatedState(targetUpAlpha)
    val ink = MaterialTheme.colorScheme.onSurface
    val tag = LocalReleasedAppCopy.current?.renderer?.languageTag ?: LocalWeaveLanguage.current.localeTag
    val percent = if (focus != null && share != null) {
        val formatter = remember(tag) { NumberFormat.getPercentInstance(Locale.forLanguageTag(tag)) }
        formatter.format(if (focus == Direction.DOWN) share.toDouble() else 1.0 - share)
    } else null
    val parts = remember(total) { total.trim('⁦', '⁩').replace(' ', ' ') }
    val number = percent ?: parts.substringBeforeLast(' ')
    val unit = when (focus) {
        Direction.DOWN -> "↓"
        Direction.UP -> "↑"
        null -> parts.substringAfterLast(' ')
    }
    Box(
        Modifier.size(diameter).drawWithCache {
            val enso = Enso(size.minDimension, Offset(size.width / 2f, size.height / 2f), density)
            onDrawBehind {
                val split = if (empty) null else 0.12f + 0.76f * progress.value
                enso.shape(split)
                val strength = if (empty || focus != null) 0f else pulse()
                // Static rings should not observe the shared clock.
                val t = if (strength > 0f) phase() else 0f
                // A bare brush at rest. Actual byte arrivals produce one easing glint and a small sway.
                rotate(1.4f * strength * sin(2f * PI.toFloat() * t)) {
                    if (empty) {
                        drawPath(enso.heavy, download, alpha = 0.3f)
                    } else {
                        drawPath(enso.heavy, download, alpha = downAlpha.value)
                        drawPath(enso.fine, upload, alpha = upAlpha.value)
                    }
                    if (strength > 0.01f) enso.glint(this, smootherStep(t), glint, strength)
                }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        if (diameter < 88.dp) {
            Icon(Icons.Rounded.SwapVert, contentDescription = null, modifier = Modifier.size(18.dp))
        } else {
            val density = LocalDensity.current
            val description = if (focus == null || percent == null) total else rememberAppOwnedCopy()(focus.label) + " " + percent
            Column(
                Modifier.fillMaxWidth(0.6f).clearAndSetSemantics { contentDescription = description },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MaterialText(
                    number, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    style = TabularNumbers, fontFamily = FontFamily.SansSerif,
                    color = when (focus) {
                        Direction.DOWN -> download
                        Direction.UP -> upload.copy(alpha = 1f)
                        null -> ink
                    },
                    fontSize = with(density) { (diameter * if (number.length > 5) 0.16f else 0.2f).toSp() },
                    lineHeight = with(density) { (diameter * 0.23f).toSp() },
                    fontWeight = FontWeight.Normal, maxLines = 1,
                )
                MaterialText(
                    unit, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = with(density) { (diameter * 0.096f).toSp() },
                    lineHeight = with(density) { (diameter * 0.133f).toSp() },
                    fontWeight = FontWeight.Medium, letterSpacing = 1.sp,
                )
            }
        }
    }
}

/**
 * Every traffic sample moves the exact share a little, and each move restarted a 480 ms outline
 * rebuild for a change nobody can see. The largest ring is under 600 dp around, so a step of this
 * size stays below one dp. Labels keep the exact share.
 */
internal fun visibleRingShare(share: Float?): Float =
    (kotlin.math.round((share ?: 0f) * RING_STEPS) / RING_STEPS).coerceIn(0f, 1f)

private const val RING_STEPS = 1000f

private fun smootherStep(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * An ensō: one brush circle, left open at the top. It starts heavy and stays heavy for the
 * download share, then lifts into a fine line for upload and dries out where the brush leaves.
 * Points are fixed per size; the two outlines are rebuilt only when the split changes.
 */
private class Enso(diameter: Float, center: Offset, density: Float) {
    private val x = FloatArray(ENSO_POINTS)
    private val y = FloatArray(ENSO_POINTS)
    private val nx = FloatArray(ENSO_POINTS)
    private val ny = FloatArray(ENSO_POINTS)
    private val width = FloatArray(ENSO_POINTS)
    private val touchDown = FloatArray(ENSO_POINTS)
    private val dryOut = FloatArray(ENSO_POINTS)
    /** Line weights follow the ring's size; the home ring is about 97 dp across. */
    private val unit = diameter / (97f * density)
    private val heavyWidth = 3.1f * density * unit
    private val fineWidth = 0.75f * density * unit
    private val glintExtra = 0.6f * density * unit
    val heavy = Path()
    val fine = Path()
    private var built: Float? = -1f

    init {
        val radius = diameter / 2f - 5f * density * unit
        val start = -PI.toFloat() / 2f - 0.2f
        val sweep = 2f * PI.toFloat() * ENSO_SWEEP
        for (i in 0 until ENSO_POINTS) {
            val u = i.toFloat() / (ENSO_POINTS - 1)
            val a = start + sweep * u
            // The small unevenness of a hand-drawn circle.
            val r = radius * (1f + 0.012f * sin(u * 7f + 1.3f) + 0.006f * sin(u * 19f))
            nx[i] = cos(a)
            ny[i] = sin(a)
            x[i] = center.x + r * nx[i]
            y[i] = center.y + r * ny[i]
            touchDown[i] = 0.55f + 0.45f * minOf(1f, u / 0.04f)
            dryOut[i] = Math.pow(minOf(1f, (1f - u) / 0.14f).toDouble(), 0.8).toFloat()
        }
    }

    fun shape(split: Float?) {
        if (split == built) return
        built = split
        val s = split ?: 0f
        for (i in 0 until ENSO_POINTS) {
            val u = i.toFloat() / (ENSO_POINTS - 1)
            // The brush lands with a press, carries the download share and lifts to a fine line.
            val lift = if (split == null) 0f else 1f - smootherStep((u - (s - 0.035f)) / 0.055f)
            val full = heavyWidth * touchDown[i] * (0.86f + 0.14f * sin(PI.toFloat() * minOf(1f, u / s.coerceAtLeast(0.01f))))
            val tail = dryOut[i]
            width[i] = (fineWidth + (full - fineWidth) * lift) * (tail + (1f - tail) * lift)
        }
        val k = if (split == null) ENSO_POINTS - 1 else (s * (ENSO_POINTS - 1)).toInt().coerceIn(1, ENSO_POINTS - 2)
        outline(heavy, 0, k)
        if (split != null) outline(fine, k, ENSO_POINTS - 1) else fine.rewind()
    }

    private fun outline(path: Path, i0: Int, i1: Int) {
        path.rewind()
        for (i in i0..i1) {
            val h = width[i] / 2f
            if (i == i0) path.moveTo(x[i] + nx[i] * h, y[i] + ny[i] * h) else path.lineTo(x[i] + nx[i] * h, y[i] + ny[i] * h)
        }
        for (i in i1 downTo i0) {
            val h = width[i] / 2f
            path.lineTo(x[i] - nx[i] * h, y[i] - ny[i] * h)
        }
        path.close()
    }

    /** A short run of light centred at [position] along the circle. */
    fun glint(scope: androidx.compose.ui.graphics.drawscope.DrawScope, position: Float, color: Color, strength: Float) {
        val half = 0.09f
        val steps = ENSO_POINTS - 1
        val first = ((position - half) * steps).toInt().coerceAtLeast(1)
        val last = (((position + half) * steps).toInt() + 1).coerceAtMost(steps)
        for (i in first..last) {
            val d = kotlin.math.abs(i.toFloat() / steps - position)
            if (d > half) continue
            val fade = cos(PI.toFloat() / 2f * d / half)
            scope.drawLine(
                color.copy(alpha = strength * fade * fade),
                Offset(x[i - 1], y[i - 1]), Offset(x[i], y[i]),
                strokeWidth = width[i] * 1.5f + glintExtra,
            )
        }
    }
}
