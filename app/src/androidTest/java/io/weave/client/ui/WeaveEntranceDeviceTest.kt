package io.weave.client.ui

import android.graphics.Rect
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

class WeaveEntranceDeviceTest {
    // createComposeRule() delegates to the same v1 rule with ComponentActivity.
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun precomposedNeighborAnimatesOnlyOnFirstSelectionAndKeepsMovingWhenDeselected() {
        compose.mainClock.autoAdvance = false
        val allowed = mutableStateOf(false)
        val mounted = mutableStateOf(true)
        val animationKey = "test/entrance/${UUID.randomUUID()}"
        // Test-only stamp uses actual stage draw, not composition or an inferred animation value.
        val phase = mutableIntStateOf(0)
        val drawn = AtomicInteger(-1)
        val stageBounds = AtomicReference<Rect>()
        var ticket = 0
        compose.setContent {
            CompositionLocalProvider(LocalWeaveEntranceEnabled provides allowed.value) {
                Box(
                    Modifier.size(64.dp).background(Color.White).testTag("entrance-stage")
                        .onGloballyPositioned {
                            val bounds = it.boundsInWindow(clipBounds = false)
                            val clipped = it.boundsInWindow(clipBounds = true)
                            val pixels = Rect(bounds.left.roundToInt(), bounds.top.roundToInt(),
                                bounds.right.roundToInt(), bounds.bottom.roundToInt())
                            // Clipping or transformed dimensions must never shift the sampled pixels.
                            stageBounds.set(
                                if (bounds == clipped && pixels.width() == it.size.width &&
                                    pixels.height() == it.size.height &&
                                    EntranceWindowCapture.validBounds(pixels.width(), pixels.height())
                                ) pixels else null,
                            )
                        }
                        .drawWithContent {
                            drawContent()
                            val stamp = phase.intValue
                            val side = EntranceWindowCapture.MARKER_SIZE_PX.toFloat()
                            // Opaque pixels in a corner, outside the center sample. Drawing only:
                            // no extra composable, layout size, animation or production mutation.
                            drawRect(Color(EntranceWindowCapture.left(stamp)), Offset.Zero, Size(side, side))
                            drawRect(Color(EntranceWindowCapture.right(stamp)), Offset(side, 0f), Size(side, side))
                            drawn.set(stamp)
                        },
                ) {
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
            val stamp = ++ticket
            val clock = compose.mainClock.currentTime
            val deadline = EntranceWindowCapture.deadlineNanos()
            compose.runOnUiThread { phase.intValue = stamp }
            compose.waitUntil(timeoutMillis = EntranceWindowCapture.remainingMillis(deadline)) {
                val observed = drawn.get()
                check(observed <= stamp) { "Unexpected future draw phase" }
                observed == stamp && stageBounds.get() != null
            }
            val bounds = checkNotNull(stageBounds.get())
            val result = EntranceWindowCapture.centerArgb(compose.activity.window, bounds, stamp, deadline)
            assertEquals("capture must not advance the manual clock", clock, compose.mainClock.currentTime)
            return Color(result)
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
