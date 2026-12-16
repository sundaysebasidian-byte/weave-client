package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.WeavePalette
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class HomeMotionScaleTest {
    private val scale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createComposeRule(effectContext = scale)

    @Test fun followsReducedMotionWithoutRecreatingThePage() {
        compose.setContent { Box(Modifier.testTag(if (homeMotionAllowed()) "moving" else "still")) }
        compose.onNodeWithTag("moving").assertExists()
        compose.runOnIdle { scale.scaleFactor = 0f }
        compose.onNodeWithTag("still").assertExists()
        compose.runOnIdle { scale.scaleFactor = 1f }
        compose.onNodeWithTag("moving").assertExists()
    }

    @Test fun reducedMotionKeepsTheFailedTipVisibleOnColdOpenAndRetry() {
        scale.scaleFactor = 0f
        val state = mutableStateOf(ConnectionState.ERROR)
        val palette = mutableStateOf(WeavePalette.MINIMAL_LIGHT)
        compose.setContent {
            FixtureShell(palette = palette.value) {
                Box(Modifier.size(240.dp, 168.dp).background(MaterialTheme.colorScheme.background).testTag("strand")) {
                    WeaveStrands(weaveStage(state.value), Modifier.fillMaxSize())
                }
            }
        }
        // At this aspect ratio only the failed tip passes below 58% height at the centre.
        // Ignore the faint vertical grid and sample a band rather than a single antialiased pixel.
        fun hasTail(): Boolean {
            val image = compose.onNodeWithTag("strand").captureToImage()
            val pixels = image.toPixelMap()
            val bg = pixels[0, image.height * 3 / 5]
            for (y in image.height * 58 / 100..image.height * 70 / 100) {
                for (x in image.width * 45 / 100..image.width * 55 / 100) {
                    val c = pixels[x, y]
                    if (abs(c.red - bg.red) + abs(c.green - bg.green) + abs(c.blue - bg.blue) > 0.16f) return true
                }
            }
            return false
        }
        assertTrue(hasTail())
        compose.runOnIdle { state.value = ConnectionState.DISCONNECTED }
        assertFalse(hasTail())
        compose.runOnIdle { palette.value = WeavePalette.MINIMAL_DARK; state.value = ConnectionState.CONNECTING }
        compose.waitForIdle()
        compose.runOnIdle { state.value = ConnectionState.ERROR }
        assertTrue(hasTail())
    }
}
