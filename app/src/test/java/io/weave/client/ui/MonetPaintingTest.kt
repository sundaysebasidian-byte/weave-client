package io.weave.client.ui

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import io.weave.client.domain.WeaveAppearanceGroup
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.MonetArt
import io.weave.client.ui.theme.paletteTokens
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonetPaintingTest {
    @Test fun palettesMatchTheFourOriginalIllustrationsOnly() {
        val palettes = WeavePalette.entries.filter { it.group == WeaveAppearanceGroup.ART }
        assertEquals(MonetArt.entries, palettes.map { MonetArt.forPalette(it) })
        assertTrue(WeavePalette.entries.filterNot { it in palettes }.all { MonetArt.forPalette(it) == null })
        assertEquals(4, MonetArt.entries.map { it.resource }.distinct().size)
    }

    @Test fun lightingUsesTheVisibleRowsAndIgnoresIsolatedBrushstrokes() {
        // One white stroke in a row of 72 shouldn't dim the whole sky. The bright
        // lower half should only matter once a larger title reaches those rows.
        val levels = MonetLighting.sample(MonetArt.SUNRISE, false, 72, 156, 36) { y, pixels ->
            pixels.fill(0x344962)
            pixels[0] = 0xFFFFFF
            if (y >= 40) pixels.fill(0xC0BDAC, 1, 17)
        }
        assertEquals(0, levels.alpha(0.2f, smallText = false, fullScreen = false))
        val title = levels.alpha(0.5f, smallText = false, fullScreen = false)
        assertTrue(title > 0)
        assertTrue(levels.alpha(0.5f, smallText = true, fullScreen = false) > title)
        assertEquals(0, levels.alpha(0.5f, smallText = true, fullScreen = true))

        val poppy = MonetLighting.sample(MonetArt.POPPY, false, 72, 156, 72) { _, pixels ->
            pixels.fill(0xF3ECCC)
            pixels[0] = 0
        }
        assertEquals(0, poppy.alpha(1f, smallText = true, fullScreen = true))
    }

    @Test fun sampledTextMeetsContrastWithoutExceedingSixtyPercentGlaze() {
        // RGB samples from the four 900 × 1950 WebPs on the same 72 × 156 grid.
        // At 360 × 780 the title, subtitle and two Home text depths end at 88/110/240/360.
        // Poppy uses the dark tail by day and the bright tail at night.
        val samples = mapOf(
            MonetArt.SUNRISE to listOf(0xB3BED1, 0xBEBDC0, 0xE2BEB1, 0xE3CAAC),
            MonetArt.LILIES to listOf(0xA7C6B0, 0xBFC0C6, 0xA2C8C9, 0xABC5DC),
            MonetArt.POPPY to listOf(0x9FBAC5, 0x99B9C7, 0x9DB9D2, 0x70888D),
            MonetArt.TWILIGHT to listOf(0x9B98C7, 0xAB95B8, 0xBF9EC3, 0xD6B5C0),
        )
        val nightPoppy = listOf(0xFCFAEB, 0xFBF9EA, 0xFEF8E8, 0xF4F7F4)
        for (art in MonetArt.entries) for (dark in listOf(false, true)) {
            val pixels = if (dark && art == MonetArt.POPPY) nightPoppy else samples.getValue(art)
            val ink = (if (dark) MonetArt.nightInk else art.ink).toArgb()
            val glaze = art.glaze(dark).toArgb()
            for ((index, rgb) in pixels.withIndex()) {
                val target = if (index == 0) 3.0 else 4.5
                val pixel = if (dark) RouteIconLegibility.blend(0, rgb, 128) else rgb
                val alpha = monetGlazeAlpha(ink, glaze, pixel, target)
                val backdrop = RouteIconLegibility.luminance(RouteIconLegibility.blend(glaze, pixel, alpha))
                val contrast = RouteIconLegibility.contrast(RouteIconLegibility.luminance(ink), backdrop)
                val opacity = if (dark) (128 + 127 * alpha / 255.0) / 255.0 else alpha / 255.0
                assertTrue("$art dark=$dark sample=$index opacity=$opacity", opacity <= 0.6)
                assertTrue("$art dark=$dark sample=$index contrast=$contrast", contrast >= target)
            }
        }
        assertEquals(21.0, RouteIconLegibility.contrast(0.0, 1.0), 0.00001)
    }

    @Test fun smallActionLabelsStayReadableOnPaperAndSelectedTabs() {
        for (palette in WeavePalette.entries) {
            val art = MonetArt.forPalette(palette) ?: continue
            val day = paletteTokens(palette, false)
            val night = paletteTokens(palette, true)
            val raised = RouteIconLegibility.blend(0xFFFFFF, night.paper.toArgb(), 18)
            val colors = listOf(
                day.ink.toArgb() to day.paper.toArgb(), night.ink.toArgb() to night.paper.toArgb(),
                art.accentInk.toArgb() to day.accent.toArgb(), night.ink.toArgb() to raised,
            )
            for ((text, fill) in colors) {
                val ratio = RouteIconLegibility.contrast(RouteIconLegibility.luminance(text), RouteIconLegibility.luminance(fill))
                assertTrue("$palette contrast $ratio", ratio >= 4.5)
            }
        }
    }

    @Test fun coverPreservesAspectAndAlignmentAcrossPhoneTabletAndPreviewSizes() {
        val source = IntSize(900, 1950)
        for (target in listOf(IntSize(320, 720), IntSize(720, 320), IntSize(360, 780), IntSize(1600, 2560),
            IntSize(2560, 1600), IntSize(156, 170), IntSize(360, 236))) {
            val decoded = monetDecodeSize(target)
            assertTrue(decoded.width <= source.width && decoded.height <= source.height)
            assertTrue(decoded == source || decoded.width >= target.width && decoded.height >= target.height)
            for (position in listOf(0f, 0.42f, 0.78f, 1f)) {
                val (offset, size) = monetCrop(decoded, target, position)
                assertTrue(size.width == decoded.width || size.height == decoded.height)
                assertTrue(offset.x in 0..(decoded.width - size.width))
                assertTrue(offset.y in 0..(decoded.height - size.height))
                assertTrue(abs(size.width * target.height - size.height * target.width) <= maxOf(target.width, target.height))
                assertEquals((decoded.height - size.height) * position, offset.y.toFloat(), 0.51f)
            }
        }
        assertEquals(IntSize(360, 780), monetDecodeSize(IntSize(360, 780)))
        assertEquals(IntSize(156, 338), monetDecodeSize(IntSize(156, 170)))
    }
}
