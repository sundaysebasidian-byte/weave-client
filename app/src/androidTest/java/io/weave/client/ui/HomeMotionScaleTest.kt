package io.weave.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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

    @Test fun followsReducedMotionWithoutRecreatingThePage() {
        compose.setContent { Box(Modifier.testTag(if (homeMotionAllowed()) "moving" else "still")) }
        compose.onNodeWithTag("moving").assertExists()
        compose.runOnIdle { scale.scaleFactor = 0f }
        compose.onNodeWithTag("still").assertExists()
        compose.runOnIdle { scale.scaleFactor = 1f }
        compose.onNodeWithTag("moving").assertExists()
    }
}
