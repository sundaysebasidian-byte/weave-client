package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.collectAsState
import io.weave.client.domain.WeaveAppearanceGroup
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.LocalWeavePalette

/**
 * The page behind every screen: the palette's canvas with one soft fall of its paper tone around
 * the upper middle, like light on a sheet. No tinted blobs: colour belongs to the palette's
 * canvas and to the few marks that mean something.
 */
@Composable
internal fun MonetAtmosphere(modifier: Modifier = Modifier) {
    val background = MaterialTheme.colorScheme.background
    val paper = MaterialTheme.colorScheme.surface
    val ink = MaterialTheme.colorScheme.primary
    val accent = MaterialTheme.colorScheme.secondary
    val strength = if (background.luminance() < 0.35f) 0.55f else 0.7f
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val motion = rememberInfiniteTransition(label = "page-atmosphere")
    val drift = if (resumed) {
        motion.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(18_000, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "page-atmosphere-drift",
        ).value
    } else {
        0.5f
    }
    Spacer(
        modifier = modifier
            .background(background)
            .drawWithCache {
                val center = Offset(size.width * 0.5f, size.height * 0.34f)
                val rx = size.width * 1.2f
                val ry = size.height * 0.7f
                val glow = Brush.radialGradient(
                    0f to paper.copy(alpha = strength), 0.7f to paper.copy(alpha = 0f),
                    center = center, radius = rx,
                )
                onDrawBehind {
                    // An ellipse: a circular gradient squeezed to the page's proportions.
                    scale(1f, ry / rx, pivot = center) { drawCircle(glow, rx, center) }
                    // Two almost-hidden arcs give every page one living signature. They drift
                    // slowly behind the content and stay far below contrast thresholds, so the
                    // weave on Home remains the only connection-specific motion.
                    val phase = drift
                    val arcSize = Size(size.width * 1.24f, size.height * 0.72f)
                    val arcTop = size.height * (0.08f + phase * 0.06f)
                    drawArc(
                        color = ink.copy(alpha = if (background.luminance() < 0.35f) 0.08f else 0.045f),
                        startAngle = 202f + phase * 10f,
                        sweepAngle = 72f,
                        useCenter = false,
                        topLeft = Offset(-size.width * 0.12f, arcTop),
                        size = arcSize,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()),
                    )
                    drawArc(
                        color = accent.copy(alpha = if (background.luminance() < 0.35f) 0.06f else 0.032f),
                        startAngle = 18f - phase * 8f,
                        sweepAngle = 58f,
                        useCenter = false,
                        topLeft = Offset(size.width * 0.04f, size.height * (0.12f - phase * 0.04f)),
                        size = Size(size.width * 1.1f, size.height * 0.64f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 0.75.dp.toPx()),
                    )
                }
            },
    )
}

@Composable
internal fun liquidGlassEdge(): Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.35f) {
        Color.White.copy(alpha = 0.17f)
    } else {
        Color.White.copy(alpha = 0.72f)
    }

@Composable
internal fun WeaveDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = 16.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.62f),
    )
}

/**
 * A thin hairline used to separate an emphasised region inside a panel (for example the actions
 * below a status summary) without stacking another card.
 */
@Composable
internal fun WeaveInsetDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

@Composable
internal fun LiquidGlassPanel(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(26.dp),
    elevation: androidx.compose.ui.unit.Dp? = null,
    showEdge: Boolean = true,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val palette = LocalWeavePalette.current
    val interaction = remember { MutableInteractionSource() }
    val indication = LocalIndication.current
    val pressModifier = if (onClick != null) Modifier.pressScale(interaction) else Modifier
    val clickModifier = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interaction,
            indication = indication,
            role = androidx.compose.ui.semantics.Role.Button,
            onClick = onClick,
        )
    } else {
        Modifier
    }
    if (palette == WeavePalette.MINIMAL_PAPER) {
        Box(modifier = modifier.then(pressModifier).clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .then(if (showEdge) Modifier.border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, shape) else Modifier)
            .then(clickModifier)) {
            content()
        }
        return
    }
    val minimal = palette.group == WeaveAppearanceGroup.MINIMAL
    val minimalWhiteGreen = palette == WeavePalette.MINIMAL_WHITE_GREEN
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.35f
    val surface = MaterialTheme.colorScheme.surface
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val secondaryContainer = MaterialTheme.colorScheme.secondaryContainer
    val tertiary = MaterialTheme.colorScheme.tertiary
    // Brushes are immutable for a palette. Cache the shader description instead of rebuilding
    // its colors and list whenever a LazyColumn composes or reuses a card.
    val glassBrush = remember(
        palette,
        dark,
        minimalWhiteGreen,
        surface,
        primaryContainer,
        secondaryContainer,
        tertiary,
    ) {
        if (minimal && dark) {
            // Only the graphite dark palette reaches here. Light falls from above: the top of the
            // card is a shade brighter and the bottom settles just below the card color.
            Brush.verticalGradient(
                0f to androidx.compose.ui.graphics.lerp(surface, Color.White, 0.045f),
                0.55f to surface,
                1f to androidx.compose.ui.graphics.lerp(surface, Color.Black, 0.12f),
            )
        } else if (minimal) {
            Brush.linearGradient(
                colors = if (minimalWhiteGreen) {
                    listOf(
                        Color.White,
                        surface,
                        androidx.compose.ui.graphics.lerp(surface, Color.White, 0.15f),
                    )
                } else {
                    listOf(
                        // A quiet neutral highlight reads as glass on a light canvas without
                        // turning every card into a high-contrast white rectangle.
                        androidx.compose.ui.graphics.lerp(surface, Color.White, 0.18f),
                        surface,
                        androidx.compose.ui.graphics.lerp(surface, primaryContainer, 0.07f),
                    )
                },
            )
        } else {
            Brush.linearGradient(
                colors = if (dark) {
                    listOf(
                        surface,
                        androidx.compose.ui.graphics.lerp(surface, secondaryContainer, 0.14f),
                        androidx.compose.ui.graphics.lerp(surface, primaryContainer, 0.18f),
                        surface,
                    )
                } else {
                    listOf(
                        androidx.compose.ui.graphics.lerp(surface, Color.White, 0.30f),
                        androidx.compose.ui.graphics.lerp(surface, primaryContainer, 0.15f),
                        androidx.compose.ui.graphics.lerp(surface, secondaryContainer, 0.16f),
                        androidx.compose.ui.graphics.lerp(surface, tertiary, 0.035f),
                        surface,
                    )
                },
            )
        }
    }
    // Every dark canvas (minimal dark, and art palettes while the system is dark) gets the lit rim.
    val minimalDark = isGraphite()
    // Graphite cards get a rim that catches light on the top edge and fades along the sides; a flat
    // grey outline looked dusty and a uniform white one drew a box around every card.
    val edgeBrush = if (minimalDark) remember { graphiteRim(top = 0.12f, bottom = 0.04f) } else null
    val edge = if (minimalDark) {
        Color.White.copy(alpha = 0.06f)
    } else if (minimal) {
        // Use the theme's neutral outline instead of a bright white stroke. It is more legible
        // on the white/green canvas and avoids the "dirty white + grey" look on adjacent cards.
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (dark) 0.58f else 0.42f)
    } else {
        liquidGlassEdge()
    }
    val panelElevation = elevation ?: if (minimal) {
        WeaveUiTokens.panelElevation
    } else {
        // The inner rim below carries most of the depth cue; keep the shadow shallow so dense
        // lists do not allocate several large blurred layers while scrolling.
        3.dp
    }
    val shadowModifier = if (panelElevation > 0.dp) {
        Modifier.shadow(
            panelElevation,
            shape,
            clip = false,
            // On the graphite canvas only a deep, dense shadow still separates a floating panel.
            ambientColor = if (minimalDark) Color.Black.copy(alpha = 0.9f) else androidx.compose.ui.graphics.DefaultShadowColor,
            spotColor = if (minimalDark) Color.Black else androidx.compose.ui.graphics.DefaultShadowColor,
        )
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .then(pressModifier)
            // Dense cards intentionally skip a zero-elevation shadow layer. The gradient and
            // cached rim carry the glass depth without asking RenderThread to blur every row.
            .then(shadowModifier)
            .clip(shape)
            .background(glassBrush)
            .then(
                if (showEdge) {
                    Modifier.border(
                        if (edgeBrush != null) {
                            BorderStroke(WeaveUiTokens.panelBorderWidth, edgeBrush)
                        } else {
                            BorderStroke(WeaveUiTokens.panelBorderWidth, edge)
                        },
                        shape,
                    )
                } else {
                    Modifier
                },
            )
            // A cached specular rim gives the panel a second glass layer without blur or per-frame
            // allocations. The preceding clip keeps the approximation inside any RoundedCornerShape.
            .drawWithCache {
                val inset = 0.8.dp.toPx()
                val innerSize = Size(
                    (size.width - inset * 2f).coerceAtLeast(0f),
                    (size.height - inset * 2f).coerceAtLeast(0f),
                )
                val outline = shape.createOutline(innerSize, layoutDirection, this)
                val stroke = androidx.compose.ui.graphics.drawscope.Stroke(0.75.dp.toPx())
                val rim = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (minimalDark) 0.11f else if (dark) 0.20f else 0.78f),
                        Color.White.copy(alpha = 0.025f),
                        edge.copy(alpha = if (minimalDark) 0.03f else if (dark) 0.15f else 0.30f),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val topLight = Brush.verticalGradient(
                    colors = listOf(Color.White.copy(alpha = if (minimalDark) 0.028f else if (dark) 0.035f else if (minimal) 0.05f else 0.10f), Color.Transparent),
                    endY = minOf(size.height, 104.dp.toPx()).coerceAtLeast(1f),
                )
                onDrawBehind {
                    // A cached stationary light wash: no backdrop capture, new layer, or animation.
                    if (showEdge) drawRect(topLight)
                    // Match the real panel silhouette; short rows no longer get an unrelated
                    // second corner radius or a flat highlight across their rounded corners.
                    // Graphite already lights its top edge through the border; a second diagonal
                    // rim there doubled the outline.
                    if (showEdge && !minimalDark) translate(inset, inset) {
                        drawOutline(outline, rim, style = stroke)
                    }
                }
            }
            .then(clickModifier),
    ) {
        content()
    }
}
