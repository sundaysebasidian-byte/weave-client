package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.unit.dp
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class HomeMotionScaleTest {
    private val scale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createComposeRule(effectContext = scale)

    @Test fun disablingAnimationsSkipsTheEntranceDelayOnTheFirstFrame() {
        scale.scaleFactor = 0f
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(48.dp).background(Color.White).testTag("instant")) {
                Box(Modifier.size(48.dp).weaveEntrance("qa/reduced/entrance", 7).background(Color.Magenta))
            }
        }
        compose.mainClock.advanceTimeBy(32)
        val image = compose.onNodeWithTag("instant").captureToImage()
        org.junit.Assert.assertEquals(Color.Magenta, image.toPixelMap()[image.width / 2, image.height / 2])
    }

    @Test fun followsReducedMotionWithoutRecreatingThePage() {
        compose.setContent { Box(Modifier.testTag(if (homeMotionAllowed()) "moving" else "still")) }
        compose.onNodeWithTag("moving").assertExists()
        compose.runOnIdle { scale.scaleFactor = 0f }
        compose.onNodeWithTag("still").assertExists()
        compose.runOnIdle { scale.scaleFactor = 1f }
        compose.onNodeWithTag("moving").assertExists()
    }
}
