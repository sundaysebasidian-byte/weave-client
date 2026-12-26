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
import io.weave.client.domain.WeaveAppearanceGroup
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.LocalWeavePalette

/**
 * The page behind every screen. Neutral palettes are one flat tone, so white cards stand on it
 * evenly and no gradient bands show; art palettes keep a soft fall of their paper tone.
 */
@Composable
internal fun MonetAtmosphere(modifier: Modifier = Modifier) {
    val background = MaterialTheme.colorScheme.background
    if (LocalWeavePalette.current.group == WeaveAppearanceGroup.MINIMAL) {
        Spacer(modifier.background(background))
        return
    }
    val paper = MaterialTheme.colorScheme.surface
    val strength = if (background.luminance() < 0.35f) 0.55f else 0.7f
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
        color = MaterialTheme.colorScheme.hairline,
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
        color = MaterialTheme.colorScheme.hairline,
    )
}

@Composable
internal fun LiquidGlassPanel(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(WeaveUiTokens.radiusLarge),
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
    if (isGraphite()) {
        // Dark cards are one flat tone. Only what floats above the page (the dock) is a step lighter.
        val floats = elevation != null && elevation >= WeaveUiTokens.navigationElevation
        Box(modifier.then(pressModifier).clip(shape)
            .background(if (floats) Graphite.floating else MaterialTheme.colorScheme.surface)
            .then(clickModifier)) {
            content()
        }
        return
    }
    if (palette == WeavePalette.MINIMAL_LIGHT) {
        // White on cool grey already reads as a card: no rim, no gradient, and a shadow only under what floats.
        val ink = MaterialTheme.colorScheme.onSurface
        val floats = elevation != null && elevation >= WeaveUiTokens.navigationElevation
        Box(modifier.then(pressModifier)
            .then(if (floats) Modifier.shadow(elevation, shape, clip = false,
                ambientColor = ink.copy(alpha = 0.14f), spotColor = ink.copy(alpha = 0.22f)) else Modifier)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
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
    val background = MaterialTheme.colorScheme.background
    // Brushes are immutable for a palette. Cache the shader description instead of rebuilding
    // its colors and list whenever a LazyColumn composes or reuses a card.
    val glassBrush = remember(
        palette,
        dark,
        minimalWhiteGreen,
        surface,
        primaryContainer,
        background,
    ) {
        if (minimal) {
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
                // One light across one sheet of glass: brighter where it enters at the top left,
                // settling into the canvas at the far corner. Two hues meeting mid-card left a seam.
                colors = if (dark) {
                    listOf(
                        androidx.compose.ui.graphics.lerp(androidx.compose.ui.graphics.lerp(surface, primaryContainer, 0.09f), Color.White, 0.035f),
                        androidx.compose.ui.graphics.lerp(surface, primaryContainer, 0.03f),
                        androidx.compose.ui.graphics.lerp(surface, background, 0.24f),
                    )
                } else {
                    listOf(
                        androidx.compose.ui.graphics.lerp(surface, Color.White, 0.45f),
                        surface,
                        androidx.compose.ui.graphics.lerp(surface, primaryContainer, 0.065f),
                    )
                },
            )
        }
    }
    val edge = if (minimal) {
        // Use the theme's neutral outline instead of a bright white stroke. It is more legible
        // on the white/green canvas and avoids the "dirty white + grey" look on adjacent cards.
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (dark) 0.58f else 0.42f)
    } else {
        liquidGlassEdge()
    }
    val ink = MaterialTheme.colorScheme.primary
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
            // Light canvases take their own ink, thinned, so a shadow never greys the paper.
            ambientColor = ink.copy(alpha = 0.20f),
            spotColor = ink.copy(alpha = 0.28f),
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
                        BorderStroke(WeaveUiTokens.panelBorderWidth, edge),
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
                        Color.White.copy(alpha = if (dark) 0.20f else 0.78f),
                        Color.White.copy(alpha = 0.025f),
                        edge.copy(alpha = if (dark) 0.15f else 0.30f),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val topLight = Brush.verticalGradient(
                    colors = listOf(Color.White.copy(alpha = if (dark) 0.035f else if (minimal) 0.05f else 0.10f), Color.Transparent),
                    endY = minOf(size.height, 104.dp.toPx()).coerceAtLeast(1f),
                )
                onDrawBehind {
                    // A cached stationary light wash: no backdrop capture, new layer, or animation.
                    if (showEdge) drawRect(topLight)
                    // Match the real panel silhouette; short rows no longer get an unrelated
                    // second corner radius or a flat highlight across their rounded corners.
                    if (showEdge) translate(inset, inset) {
                        drawOutline(outline, rim, style = stroke)
                    }
                }
            }
            .then(clickModifier),
    ) {
        content()
    }
}

/** The outline at just over half its own strength, for lines inside a card. */
internal val androidx.compose.material3.ColorScheme.hairline: Color
    get() = outlineVariant.let { it.copy(alpha = it.alpha * 0.6f) }
