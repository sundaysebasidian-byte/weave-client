package io.weave.client.ui

import io.weave.client.ui.RouteIconLegibility.Matte
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteIconLegibilityTest {
    private fun sample(vararg pixels: Int): Matte = RouteIconLegibility.Samples().apply {
        pixels.forEach(::add)
    }.matte()

    @Test fun transparentWhiteBrandGetsDarkMatteAndTransparentDarkBrandGetsLightMatte() {
        assertEquals(Matte.DARK, sample(0, 0xFFFDFEFF.toInt(), 0xADFDFEFF.toInt(), 0))
        assertEquals(Matte.LIGHT, sample(0, 0xFF101010.toInt(), 0xC0101010.toInt(), 0))
    }

    @Test fun fullyOpaqueBrandAndBalancedCutoutKeepTheTheme() {
        assertEquals(Matte.THEME, sample(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()))
        assertEquals(Matte.THEME, sample(0xFF901D4E.toInt(), 0xFFFCFCFC.toInt()))
        assertEquals(Matte.THEME, sample(0, 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0))
    }

    @Test fun invisiblePixelsCannotAffectVisibleArtwork() {
        assertEquals(Matte.MISSING, sample(0x00111111, 0x00FFFFFF, 0x0FFFFFFF))
        assertEquals(Matte.LIGHT, sample(*IntArray(144) { if (it == 32) 0xFF000000.toInt() else 0x00FFFFFF }))
    }

    @Test fun contrastOfTheSelectedFallbackInkNeverDropsBelow4Point5() {
        for (i in 0..1000) {
            val luma = i / 1000.0
            assertTrue(maxOf(RouteIconLegibility.contrast(luma, 0.0), RouteIconLegibility.contrast(luma, 1.0)) >= 4.5)
        }
    }
}
