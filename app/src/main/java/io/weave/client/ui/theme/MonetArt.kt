package io.weave.client.ui.theme

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import io.weave.client.R
import io.weave.client.domain.WeavePalette

/** Ink and glaze belong to the painting only. Paper surfaces keep their PaletteTokens. */
internal enum class MonetArt(
    @get:DrawableRes val resource: Int,
    val ink: Color,
    private val daylight: Color,
    val previewPosition: Float,
) {
    SUNRISE(R.drawable.monet_sunrise, Color(0xFFFFF8EC), Color(0xFF172C45), 0.35f),
    LILIES(R.drawable.monet_lilies, Color(0xFFFFFDF6), Color(0xFF143A40), 0.62f),
    POPPY(R.drawable.monet_poppy, Color(0xFF4A4256), Color(0xFFFFF9F0), 0.635f),
    TWILIGHT(R.drawable.monet_twilight, Color(0xFFFFF6E4), Color(0xFF22264E), 0.38f);

    // The pale sky needs a violet shade at night even after the painting is dimmed.
    fun glaze(dark: Boolean): Color = if (dark && this == POPPY) Color(0xFF201A26) else daylight

    val accentInk: Color get() = when (this) {
        POPPY -> ink
        SUNRISE -> Color(0xFF263A54)
        else -> daylight
    }

    companion object {
        val nightInk = Color(0xFFF4EDE2)
        fun forPalette(palette: WeavePalette): MonetArt? = when (palette) {
            WeavePalette.IMPRESSION_SUNRISE -> SUNRISE
            WeavePalette.WATER_LILIES -> LILIES
            WeavePalette.POPPY_FIELD -> POPPY
            WeavePalette.TWILIGHT_GARDEN -> TWILIGHT
            else -> null
        }
    }
}
