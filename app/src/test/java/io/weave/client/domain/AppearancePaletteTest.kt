package io.weave.client.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearancePaletteTest {
    @Test
    fun `network preferences default to following the system appearance`() {
        assertEquals(WeavePalette.MINIMAL_SYSTEM, NetworkPreferences().weavePalette)
    }

    @Test
    fun `system appearance resolves to minimal light or dark`() {
        assertEquals(WeavePalette.MINIMAL_DARK, WeavePalette.MINIMAL_SYSTEM.resolve(systemDark = true))
        assertEquals(WeavePalette.MINIMAL_LIGHT, WeavePalette.MINIMAL_SYSTEM.resolve(systemDark = false))
        for (palette in WeavePalette.entries - WeavePalette.MINIMAL_SYSTEM) {
            assertEquals(palette, palette.resolve(systemDark = true))
            assertEquals(palette, palette.resolve(systemDark = false))
        }
    }

    @Test
    fun `navigation has four fixed destinations`() {
        assertEquals(
            listOf(
                NavigationItem.HOME,
                NavigationItem.ROUTES,
                NavigationItem.SUBSCRIPTIONS,
                NavigationItem.SETTINGS,
            ),
            NavigationItem.entries.toList(),
        )
    }

    @Test
    fun `appearance choices are grouped into two categories`() {
        assertEquals(
            listOf(
                WeavePalette.MINIMAL_SYSTEM,
                WeavePalette.MINIMAL_LIGHT,
                WeavePalette.MINIMAL_WHITE_GREEN,
                WeavePalette.MINIMAL_DARK,
                WeavePalette.MINIMAL_PAPER,
            ),
            WeavePalette.entries.filter { it.group == WeaveAppearanceGroup.MINIMAL },
        )
        assertEquals(
            listOf(
                WeavePalette.IMPRESSION_SUNRISE,
                WeavePalette.WATER_LILIES,
                WeavePalette.POPPY_FIELD,
                WeavePalette.TWILIGHT_GARDEN,
            ),
            WeavePalette.entries.filter { it.group == WeaveAppearanceGroup.ART },
        )
    }

    @Test
    fun `historical art choices remain art choices`() {
        assertTrue(WeavePalette.IMPRESSION_SUNRISE.group == WeaveAppearanceGroup.ART)
        assertFalse(WeavePalette.MINIMAL_LIGHT.group == WeaveAppearanceGroup.ART)
    }

    @Test
    fun `only minimal dark variants force a dark canvas`() {
        assertFalse(WeavePalette.MINIMAL_SYSTEM.forceDark)
        assertFalse(WeavePalette.MINIMAL_LIGHT.forceDark)
        assertFalse(WeavePalette.MINIMAL_WHITE_GREEN.forceDark)
        assertTrue(WeavePalette.MINIMAL_DARK.forceDark)
        assertFalse(WeavePalette.IMPRESSION_SUNRISE.forceDark)
    }
}
