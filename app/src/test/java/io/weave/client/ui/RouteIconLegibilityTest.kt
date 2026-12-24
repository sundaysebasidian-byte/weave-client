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

    @Test fun fullyOpaqueBrandKeepsTheTheme() {
        assertEquals(Matte.THEME, sample(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()))
        assertEquals(Matte.THEME, sample(0xFF901D4E.toInt(), 0xFFFCFCFC.toInt()))
    }

    @Test fun roundIconBringsItsOwnPlateButAFilledGlyphDoesNot() {
        fun filled(share: Int) = sample(*IntArray(100) { if (it < share) 0xFFFFFFFF.toInt() else 0 })
        assertEquals(Matte.PLATE, filled(74))
        assertEquals(Matte.DARK, filled(50))
    }

    @Test fun balancedOppositeInksGetAStableNeutralMatteButTinyAccentsDoNot() {
        assertEquals("MID", sample(0, 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0).name)
        assertEquals(Matte.LIGHT, sample(*IntArray(12), *IntArray(11) { 0xFF000000.toInt() }, 0xFFFFFFFF.toInt()))
        assertEquals(Matte.DARK, sample(*IntArray(12), *IntArray(11) { 0xFFFFFFFF.toInt() }, 0xFF000000.toInt()))
    }

    @Test fun sparseGridHitsRequestAnExactPassButOrdinaryIconsDoNot() {
        fun sparse(visible: Int) = RouteIconLegibility.Samples().apply {
            repeat(144) { add(if (it < visible) 0xFFFFFFFF.toInt() else 0x0FFFFFFF) }
        }.isSparse()
        assertTrue(sparse(0))
        assertTrue(sparse(1))
        assertTrue(sparse(12))
        assertTrue(!sparse(13))
        assertTrue(!sparse(144))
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
