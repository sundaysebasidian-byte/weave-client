package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class WeaveEntranceDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun precomposedNeighborAnimatesOnlyOnFirstSelectionAndKeepsMovingWhenDeselected() {
        compose.mainClock.autoAdvance = false
        val allowed = mutableStateOf(false)
        val mounted = mutableStateOf(true)
        val animationKey = "test/entrance/${UUID.randomUUID()}"
        compose.setContent {
            CompositionLocalProvider(LocalWeaveEntranceEnabled provides allowed.value) {
                Box(Modifier.size(64.dp).background(Color.White).testTag("entrance-stage")) {
                    if (mounted.value) {
                        Box(
                            Modifier.fillMaxSize()
                                .weaveEntrance(animationKey, index = 8, enabled = true)
                                .background(Color.Magenta),
                        )
                    }
                }
            }
        }

        fun center(): Color {
            val image = compose.onNodeWithTag("entrance-stage").captureToImage()
            return image.toPixelMap()[image.width / 2, image.height / 2]
        }

        compose.mainClock.advanceTimeBy(64)
        assertEquals("an unselected neighbor must not consume the entrance", Color.Magenta, center())
        compose.runOnIdle { allowed.value = true }
        compose.mainClock.advanceTimeBy(64) // less than the 224ms cascade delay
        assertEquals("the same composition animates when selected", Color.White, center())
        compose.runOnIdle { allowed.value = false }
        compose.mainClock.advanceTimeBy(64)
        assertEquals("deselecting a playing page does not interrupt the entrance", Color.White, center())
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("the running entrance still settles", Color.Magenta, center())
        compose.runOnIdle { mounted.value = false }
        compose.mainClock.advanceTimeBy(64)
        assertEquals(Color.White, center())
        compose.runOnIdle { allowed.value = true; mounted.value = true }
        compose.mainClock.advanceTimeBy(64)
        assertEquals("revisiting after disposal must not replay", Color.Magenta, center())
    }
}
