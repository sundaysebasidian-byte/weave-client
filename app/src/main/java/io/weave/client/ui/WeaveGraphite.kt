package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import io.weave.client.ui.theme.GraphiteTones
import io.weave.client.ui.theme.LocalGraphiteTones
import io.weave.client.ui.theme.MinimalGraphiteTones

/*
 * The dark finish ("深色模式", and every art palette while the system is dark). It is flat: a card,
 * a control on it and a dialog differ by tone only, with no gradients, lit rims or shadows. Light
 * palettes keep their own treatment and never reach these helpers. The tones come from the theme,
 * so an art palette keeps its own hue.
 */

@Composable
@ReadOnlyComposable
internal fun isGraphite(): Boolean = LocalGraphiteTones.current != null

internal object Graphite {
    /** A control on a card: selected segment, dock pill, icon tile. */
    val raised: Color
        @Composable @ReadOnlyComposable get() = tones().raised
    /** The track under it: segmented control, unchecked switch. */
    val sunken: Color
        @Composable @ReadOnlyComposable get() = tones().sunken
    /** Dialogs float one step above cards. */
    val floating: Color
        @Composable @ReadOnlyComposable get() = tones().floating
    val thumbOff: Color
        @Composable @ReadOnlyComposable get() = tones().thumbOff

    @Composable
    @ReadOnlyComposable
    private fun tones(): GraphiteTones = LocalGraphiteTones.current ?: MinimalGraphiteTones
}

/** A small control on a card, told apart by its tone alone. */
internal fun Modifier.graphiteRaised(shape: Shape, base: Color): Modifier = clip(shape).background(base)

/** The track such a control sits on. */
internal fun Modifier.graphiteSunken(shape: Shape, base: Color): Modifier = clip(shape).background(base)
