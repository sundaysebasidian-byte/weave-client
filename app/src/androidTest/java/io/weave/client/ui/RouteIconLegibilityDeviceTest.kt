package io.weave.client.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class RouteIconLegibilityDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun transparentBrandPixelsKeepTheirInkAndTheirMatteAcrossThemes() {
        val palette = mutableStateOf(WeavePalette.MINIMAL_SYSTEM)
        val dark = mutableStateOf(false)
        val white = checkNotNull(legibleRouteIconArtwork(glyph(AndroidColor.WHITE).asImageBitmap()))
        val black = checkNotNull(legibleRouteIconArtwork(glyph(AndroidColor.BLACK).asImageBitmap()))
        val twoTone = checkNotNull(legibleRouteIconArtwork(glyph(AndroidColor.WHITE).apply {
            for (y in 15..32) for (x in 15..23) setPixel(x, y, AndroidColor.BLACK)
        }.asImageBitmap()))
        assertEquals(RouteIconLegibility.Matte.MID, twoTone.matte)
        assertEquals(RouteIconLegibility.Matte.DARK, white.matte)
        assertEquals(RouteIconLegibility.Matte.LIGHT, black.matte)
        assertNull(legibleRouteIconArtwork(glyph(AndroidColor.TRANSPARENT).asImageBitmap()))
        compose.setContent {
            WeaveTheme(palette.value, dark.value) {
                Row {
                    Box(Modifier.testTag("white-glyph")) { RouteAppBadge(white, "W", 0xFFF2DDEE, 36.dp, 32.dp, 12.dp) }
                    Box(Modifier.testTag("black-glyph")) { RouteAppBadge(black, "B", 0xFFF2DDEE, 36.dp, 32.dp, 12.dp) }
                    Box(Modifier.testTag("two-tone-glyph")) { RouteAppBadge(twoTone, "BW", 0xFFF2DDEE, 36.dp, 32.dp, 12.dp) }
                    Box(Modifier.testTag("missing-glyph")) { RouteAppBadge(null, "QX", 0xFFF2DDEE, 36.dp, 32.dp, 12.dp) }
                }
            }
        }
        val cases = WeavePalette.entries.map { it to false } + (WeavePalette.MINIMAL_SYSTEM to true)
        for ((p, systemDark) in cases) {
            compose.runOnIdle { palette.value = p; dark.value = systemDark }
            checkPixels("white-glyph", AndroidColor.WHITE, RouteIconLegibility.DARK_MATTE)
            checkPixels("black-glyph", AndroidColor.BLACK, RouteIconLegibility.LIGHT_MATTE)
            val twoTonePixels = compose.onNodeWithTag("two-tone-glyph").captureToImage().asAndroidBitmap()
            val y = twoTonePixels.height / 2
            assertEquals(AndroidColor.BLACK, twoTonePixels.getPixel(twoTonePixels.width * 2 / 5, y))
            assertEquals(AndroidColor.WHITE, twoTonePixels.getPixel(twoTonePixels.width * 3 / 5, y))
            assertEquals(RouteIconLegibility.MID_MATTE, twoTonePixels.getPixel(twoTonePixels.width / 4, y))
            compose.onNodeWithTag("missing-glyph").assertIsDisplayed()
            compose.onNodeWithText("QX").assertDoesNotExist()
        }
    }

    @Test fun offGridThinStrokesStillInfluenceTheMatteWhenOneGridPixelIsVisible() {
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
            // Centers for the 12×12 sample grid fall at 2, 6, 10, ... . Only the dot is sampled.
            for (y in 14..33) {
                setPixel(15, y, AndroidColor.BLACK)
                setPixel(29, y, AndroidColor.WHITE)
            }
            setPixel(18, 18, AndroidColor.WHITE)
        }
        val artwork = checkNotNull(legibleRouteIconArtwork(bitmap.asImageBitmap()))
        assertEquals(RouteIconLegibility.Matte.MID, artwork.matte)
        assertEquals(AndroidColor.BLACK, artwork.image.asAndroidBitmap().getPixel(15, 24))
        assertEquals(AndroidColor.WHITE, artwork.image.asAndroidBitmap().getPixel(29, 24))
    }

    private fun checkPixels(tag: String, ink: Int, matte: Int) {
        val image = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        assertEquals(ink, image.getPixel(image.width / 2, image.height / 2))
        assertEquals(matte, image.getPixel(image.width / 4, image.height / 2))
    }

    private fun glyph(ink: Int): Bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
        for (y in 15..32) for (x in 15..32) setPixel(x, y, ink)
    }
}
