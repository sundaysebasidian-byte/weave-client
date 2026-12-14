package io.weave.client.ui

import android.animation.ValueAnimator
import android.content.res.Configuration
import android.os.Build
import android.util.TypedValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class LaunchAppearanceTest {
    private val scale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createComposeRule(effectContext = scale)

    @Test fun startingWindowAndBarsMatchDayNightAndFixedOverrides() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        for (night in listOf(false, true)) {
            val config = Configuration(app.resources.configuration)
            val mode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            val resources = app.createConfigurationContext(config).resources
            fun checkStyle(id: Int, dark: Boolean) {
                val theme = resources.newTheme().apply { applyStyle(id, true) }
                fun value(attr: Int): Int {
                    val out = TypedValue()
                    assertTrue(theme.resolveAttribute(attr, out, true))
                    return out.data
                }
                val canvas = if (dark) 0xFF0C0D10.toInt() else 0xFFF4F6F8.toInt()
                assertEquals(canvas, value(android.R.attr.windowBackground))
                assertEquals(!dark, value(android.R.attr.windowLightStatusBar) != 0)
                if (Build.VERSION.SDK_INT >= 27) assertEquals(!dark, value(android.R.attr.windowLightNavigationBar) != 0)
                if (Build.VERSION.SDK_INT >= 31) assertEquals(canvas, value(android.R.attr.windowSplashScreenBackground))
            }
            checkStyle(R.style.Theme_Weave, night)
            if (Build.VERSION.SDK_INT >= 31) {
                checkStyle(R.style.Theme_Weave_LaunchLight, false)
                checkStyle(R.style.Theme_Weave_LaunchDark, true)
            }
        }
    }

    @Test fun zeroMotionStartsSettledAndReenablingDoesNotReplay() {
        scale.scaleFactor = 0f
        compose.mainClock.autoAdvance = false
        var clicks = 0
        compose.setContent {
            Box(Modifier.launchEntrance(true).size(70.dp).background(Color.Black)
                .clickable { clicks++ }.testTag("launch-target"))
        }
        val target = compose.onNodeWithTag("launch-target").assertHasClickAction()
        val start = target.fetchSemanticsNode().boundsInRoot
        assertEquals(0f, start.top, 0.5f)
        target.performTouchInput { click() }
        compose.runOnIdle { scale.scaleFactor = 1f }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(start, target.fetchSemanticsNode().boundsInRoot)
        assertEquals(1, clicks)
    }

    @Test fun firstFrameAcceptsInputAndEntranceSettlesOnce() {
        compose.mainClock.autoAdvance = false
        var clicks = 0
        compose.setContent {
            Box(Modifier.launchEntrance(true).size(70.dp).clickable { clicks++ }.testTag("launch-target"))
        }
        val target = compose.onNodeWithTag("launch-target").assertHasClickAction()
        val start = target.fetchSemanticsNode().boundsInRoot
        if (ValueAnimator.areAnimatorsEnabled()) assertTrue(start.top > 0f)
        target.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(WeaveMotion.QUICK_MS + 64L)
        assertEquals(0f, target.fetchSemanticsNode().boundsInRoot.top, 0.5f)
        assertEquals(1, clicks)
    }
}
