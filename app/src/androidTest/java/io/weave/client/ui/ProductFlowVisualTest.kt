package io.weave.client.ui

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import io.weave.client.MainActivity
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Screenshots and navigation assertions of the real app on an isolated, empty QA device. */
class ProductFlowVisualTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun capturePrimaryFlows() {
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Weave").fetchSemanticsNodes().isNotEmpty() }
        capture("home")
        compose.onAllNodesWithText("Subscriptions").onLast().performClick()
        compose.waitForIdle()
        capture("subscriptions")
        compose.onAllNodesWithText("Settings").onLast().performClick()
        compose.waitForIdle()
        capture("settings")
        // Back to Home verifies that navigation state and the empty first-run view survive.
        compose.onAllNodesWithText("Connect").onLast().performClick()
        compose.onNodeWithText("Weave").assertIsDisplayed()
    }

    @Test fun bodySwipeStepsAndDockFollowsTheFingerWithoutCommittingCancelledDrags() {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("navigation-tab-HOME").fetchSemanticsNodes().isNotEmpty() }
        val dock = compose.onNodeWithTag("navigation-dock")
        val body = compose.onNodeWithTag("navigation-content")
        compose.onNodeWithTag("navigation-tab-HOME").performClick().assertIsSelected()
        body.performTouchInput {
            swipe(start = androidx.compose.ui.geometry.Offset(width * 0.75f, height * 0.4f),
                end = androidx.compose.ui.geometry.Offset(width * 0.25f, height * 0.4f))
        }
        compose.onNodeWithTag("navigation-tab-ROUTES").assertIsSelected()
        body.performTouchInput { swipeUp() }
        compose.onNodeWithTag("navigation-tab-ROUTES").assertIsSelected()
        dock.performTouchInput { swipe(Offset(width * .38f, centerY), Offset(width * .88f, centerY)) }
        compose.onNodeWithTag("navigation-tab-SETTINGS").assertIsSelected()
        dock.performTouchInput {
            down(Offset(width * .88f, centerY))
            moveTo(Offset(width * .15f, centerY))
            cancel()
        }
        compose.onNodeWithTag("navigation-tab-SETTINGS").assertIsSelected()
        dock.performTouchInput { swipe(Offset(width * .88f, centerY), Offset(width * .62f, centerY)) }
        compose.onNodeWithTag("navigation-tab-SUBSCRIPTIONS").assertIsSelected()
        compose.onNodeWithTag("navigation-tab-HOME").performClick().assertIsSelected()
    }

    /** Offline gesture regression, not a frame-rate benchmark. Never touches the VPN or real data. */
    @Test fun reversingFastVerticalFlingsDoesNotNavigateOrLoseTheHomeActions() {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("navigation-tab-HOME").fetchSemanticsNodes().isNotEmpty() }
        val body = compose.onNodeWithTag("navigation-content")
        for (page in listOf("HOME", "ROUTES", "SUBSCRIPTIONS", "SETTINGS")) {
            val tab = compose.onNodeWithTag("navigation-tab-$page")
            tab.performClick().assertIsSelected()
            body.performTouchInput {
                val high = Offset(centerX, height * 0.27f)
                val low = Offset(centerX, height * 0.67f)
                repeat(3) {
                    swipe(low, high, durationMillis = 80)
                    swipe(high, low, durationMillis = 80)
                }
            }
            tab.assertIsSelected()
            compose.onNodeWithTag("navigation-dock").assertIsDisplayed()
        }
        compose.onNodeWithTag("navigation-tab-HOME").performClick()
        compose.onNodeWithTag("home-primary-action").assertIsDisplayed()
        compose.onNodeWithTag("home-exit-choice").assertIsDisplayed()
    }

    @Test fun settingsSearchLeavesRoomForTheRealAndroidKeyboard() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun activityOwnsKeys(): Boolean {
            var focused = false
            instrumentation.runOnMainSync { focused = compose.activity.window.decorView.hasWindowFocus() }
            return focused
        }
        fun hasNode(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        var lastSkip = false
        var lastTab = false
        var lastFocus = false
        withUiInputFailureEvidence({
            "settings-entry-skip-$lastSkip-tab-$lastTab-activity-focus-$lastFocus"
        }) {
            compose.waitUntil(20_000) {
                lastSkip = hasNode("quick-start-skip")
                lastTab = hasNode("navigation-tab-SETTINGS")
                lastFocus = activityOwnsKeys()
                lastSkip || (lastTab && lastFocus)
            }
        }
        if (hasNode("quick-start-skip")) {
            compose.onNodeWithTag("quick-start-skip").assertIsDisplayed().performTouchInput { click() }
        }
        // Semantics can click a tab in the underlying composition even if another window owns input.
        // Use a real tab tap only after the visible app, not a welcome dialog, owns the keys.
        compose.waitUntil(12_000) { hasNode("navigation-tab-SETTINGS") && activityOwnsKeys() }
        compose.onNodeWithTag("navigation-tab-SETTINGS").performTouchInput { click() }.assertIsSelected()
        compose.waitUntil(12_000) { hasNode("settings-open-search") && activityOwnsKeys() }
        val list = compose.onNodeWithTag("settings-list")
        val fullHeight = list.fetchSemanticsNode().boundsInRoot.height
        compose.onNodeWithTag("settings-open-search").performTouchInput { click() }
        val search = compose.onNodeWithTag("settings-search")
        search.assertIsFocused()
        fun keyboardVisible(): Boolean {
            var visible = false
            instrumentation.runOnMainSync {
                visible = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            return visible
        }
        compose.waitUntil(12_000) { keyboardVisible() }
        search.performTextInput("weave-qa-no-hit-948")
        assertTrue(keyboardVisible())
        assertTrue(list.fetchSemanticsNode().boundsInRoot.height < fullHeight)
        compose.onNodeWithTag("settings-no-match").assertIsDisplayed()
        val phase = InstrumentationRegistry.getArguments().getString("qaPhase", "baseline")
        val folder = File(compose.activity.getExternalFilesDir(null), "qa/$phase").apply { mkdirs() }
        val visibleScreen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(folder, "settings-keyboard.png").outputStream().use {
                check(visibleScreen.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            visibleScreen.recycle()
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(12_000) { !keyboardVisible() }
        search.assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        search.assertDoesNotExist()
        compose.onNodeWithTag("settings-overview").assertIsDisplayed()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val phase = InstrumentationRegistry.getArguments().getString("qaPhase", "baseline")
        val directory = File(compose.activity.getExternalFilesDir(null), "qa/$phase").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
