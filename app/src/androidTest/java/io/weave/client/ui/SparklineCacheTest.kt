package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SparklineCacheTest {
    @get:Rule val compose = createComposeRule()

    @Test fun replacingTrafficSamplesInvalidatesTheCachedArea() {
        val samples = mutableStateOf(listOf(1L, 8L, 1L))
        compose.setContent {
            Sparkline(samples.value, Modifier.requiredSize(100.dp, 40.dp).background(Color.White).testTag("chart"), Color.Black)
        }
        fun centerRed(): Float {
            val image = compose.onNodeWithTag("chart").captureToImage()
            return image.toPixelMap()[image.width / 2, image.height / 2].red
        }
        val filled = centerRed()
        compose.runOnIdle { samples.value = listOf(8L, 1L, 8L) }
        assertTrue("the center should no longer be under the line", centerRed() > filled + 0.04f)
    }
}
