package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.LocalWeavePalette

/*
 * The finish of the dark ("深色模式") palette only. On a near-black canvas a drop shadow is invisible,
 * so depth comes from light instead: surfaces are a touch brighter at the top, their rims catch light
 * on the upper edge and fade along the sides, raised controls sit on recessed tracks. Every other
 * palette keeps its own treatment and never reaches these helpers.
 */

@Composable
@ReadOnlyComposable
internal fun isGraphite(): Boolean = LocalWeavePalette.current == WeavePalette.MINIMAL_DARK

internal object Graphite {
    // State outlines need more contrast than the decorative, directional rim.
    const val stateOutlineAlpha = 0.50f
    /** A control lifted off a card: selected segment, dock pill, icon tile. */
    val raised = Color(0xFF25272C)
    /** A track pressed into a card: segmented control, unchecked switch. */
    val sunken = Color(0xFF0F1013)
    /** Dialogs float one step above cards. */
    val floating = Color(0xFF1B1C20)
    val thumbOff = Color(0xFF82888F)
}

/** A rim that is bright where light falls on the top edge and nearly gone along the sides and bottom. */
internal fun graphiteRim(top: Float = 0.13f, bottom: Float = 0.035f): Brush = Brush.verticalGradient(
    0f to Color.White.copy(alpha = top),
    0.32f to Color.White.copy(alpha = bottom * 1.5f),
    1f to Color.White.copy(alpha = bottom),
)

/** A recessed lip: shaded on the top edge where the surface dips, catching light at the bottom. */
internal fun graphiteSunkenRim(): Brush = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.55f),
    1f to Color.White.copy(alpha = 0.055f),
)

/** A small control lifted off its surface: lit from above with a glinting top edge. */
internal fun Modifier.graphiteRaised(shape: Shape, base: Color = Graphite.raised, rim: Dp = 0.5.dp): Modifier =
    clip(shape)
        .background(Brush.verticalGradient(listOf(lerp(base, Color.White, 0.05f), base)))
        .border(rim, graphiteRim(top = 0.14f, bottom = 0.03f), shape)

/** A track pressed into its surface. */
internal fun Modifier.graphiteSunken(shape: Shape): Modifier =
    clip(shape)
        .background(Graphite.sunken)
        .border(0.5.dp, graphiteSunkenRim(), shape)
