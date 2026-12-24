package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PrimaryActionLightDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyTheConnectingStateMovesTheArcAndGeometryFollowsSizeChanges() {
        val connecting = mutableStateOf(false)
        val connected = mutableStateOf(false)
        val disc = mutableStateOf(46.dp)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color.Cyan)) {
                Box(Modifier.size(150.dp).background(Color.Black).testTag("action-frame"), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(disc.value).primaryActionLight(connecting.value, connected.value))
                }
            }
        }
        // 150 dp is not a whole number of pixels, so the outermost row blends with whatever is behind.
        fun frame() = compose.onNodeWithTag("action-frame").captureToImage().asAndroidBitmap()
            .let { android.graphics.Bitmap.createBitmap(it, 1, 1, it.width - 2, it.height - 2) }
        compose.mainClock.advanceTimeBy(96)
        val idle = frame()
        // Interrupt the success pulse before it finishes. A cancelled animation must not
        // leave a permanent glow on a disconnected button.
        compose.runOnIdle { connected.value = true }
        compose.mainClock.advanceTimeBy(256)
        assertFalse(idle.sameAs(frame()))
        compose.runOnIdle { connected.value = false }
        compose.mainClock.advanceTimeBy(2_000)
        assertTrue(idle.sameAs(frame()))
        compose.runOnIdle { connecting.value = true }
        compose.mainClock.advanceTimeBy(112)
        val moving = frame()
        assertFalse(idle.sameAs(moving))
        compose.mainClock.advanceTimeBy(176)
        assertFalse(moving.sameAs(frame()))
        compose.runOnIdle { connecting.value = false; connected.value = true }
        compose.mainClock.advanceTimeBy(2_000)
        val live = frame()
        assertFalse(idle.sameAs(live))
        compose.mainClock.advanceTimeBy(184)
        assertTrue(live.sameAs(frame()))
        compose.runOnIdle { disc.value = 68.dp }
        compose.mainClock.advanceTimeBy(96)
        assertFalse(live.sameAs(frame()))
    }
}
