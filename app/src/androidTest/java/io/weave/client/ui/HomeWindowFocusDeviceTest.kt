package io.weave.client.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.weave.client.domain.RoutingMode
import io.weave.client.ui.theme.WeaveTheme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class HomeWindowFocusDeviceTest {
    @get:Rule val compose = createComposeRule(effectContext = object : MotionDurationScale {
        override val scaleFactor = 1f
    })

    @Test fun focusedDialogPausesHomeFramesWhileActivityRemainsResumed() {
        val openDialog = mutableStateOf(false)
        val hostFocused = AtomicBoolean(false)
        val hostResumed = AtomicBoolean(false)
        val frameReads = AtomicInteger()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val focus = LocalWindowInfo.current.isWindowFocused
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            SideEffect {
                hostFocused.set(focus)
                hostResumed.set(lifecycle.currentState == Lifecycle.State.RESUMED)
            }
            WeaveTheme {
                WeaveStrands(WeaveStage.WOVEN, RoutingMode.RULE, Modifier.size(160.dp), traffic = {
                    // The woven-stage ticker reads this input once per frame.
                    frameReads.incrementAndGet()
                    0L
                })
                if (openDialog.value) Dialog(onDismissRequest = {}) { Text("Modal fixture") }
            }
        }

        fun waitWithFrames(condition: () -> Boolean) = compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            condition()
        }

        waitWithFrames { hostFocused.get() && frameReads.get() >= 3 }
        compose.runOnIdle { openDialog.value = true }
        waitWithFrames { !hostFocused.get() }
        // Allow observer/cancellation publication before selecting the paused interval.
        compose.mainClock.advanceTimeBy(64)
        val before = compose.runOnIdle {
            assertTrue("Only window focus should move to the dialog", hostResumed.get())
            frameReads.get()
        }
        compose.mainClock.advanceTimeBy(256)
        compose.runOnIdle { assertEquals(before, frameReads.get()) }
        compose.runOnIdle { openDialog.value = false }
        waitWithFrames { hostFocused.get() && frameReads.get() > before }
    }
}
