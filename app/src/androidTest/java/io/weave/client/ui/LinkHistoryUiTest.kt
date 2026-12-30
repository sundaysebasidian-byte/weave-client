package io.weave.client.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.weave.client.core.diagnostics.LinkHistoryView
import io.weave.client.core.diagnostics.LinkTimeline
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LinkHistoryUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun prunedPageDoesNotReturnWhenHistoryGrowsAgain() {
        val entries = LinkTimeline().apply {
            for (minute in 1..17) observe(minute.toLong(), LinkTimeline.Transport.WIFI,
                if (minute % 2 == 0) LinkTimeline.Validation.YES else LinkTimeline.Validation.NO)
        }.entries()
        var state by mutableStateOf(LinkHistoryView(loaded = true, enabled = true, entries = entries))
        var older = ""
        compose.setContent {
            older = androidx.compose.ui.res.stringResource(io.weave.client.R.string.link_history_older)
            WeaveTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LinkHistoryContent(state, enable = {}, clear = {}, retry = {})
                }
            }
        }
        compose.waitForIdle()
        val button = compose.onNodeWithText(older)
        repeat(2) { button.performScrollTo().performClick() }
        button.assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(entries = entries.takeLast(9)) }
        button.assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(entries = entries) }
        button.assertIsEnabled()
    }

    @Test fun adjacentWifiMobileSummaryNeverBridgesAnUncertainDefaultNetwork() {
        val journal = LinkTimeline().apply {
            observe(1, LinkTimeline.Transport.WIFI, LinkTimeline.Validation.YES)
            observe(2, LinkTimeline.Transport.CELLULAR, LinkTimeline.Validation.NO)
            observe(2, LinkTimeline.Transport.CELLULAR, LinkTimeline.Validation.YES)
            observe(3, LinkTimeline.Transport.WIFI, LinkTimeline.Validation.YES)
            observe(4, LinkTimeline.Transport.VPN_ONLY, LinkTimeline.Validation.UNKNOWN)
            observe(5, LinkTimeline.Transport.CELLULAR, LinkTimeline.Validation.YES)
            observe(6, LinkTimeline.Transport.NO_DEFAULT, LinkTimeline.Validation.UNKNOWN)
            observe(7, LinkTimeline.Transport.WIFI, LinkTimeline.Validation.YES)
        }
        var state by mutableStateOf(LinkHistoryView(loaded = true, enabled = true, entries = journal.entries()))
        var expectedScope = ""
        var expectedForward = ""
        var expectedReverse = ""
        compose.setContent { WeaveTheme {
            val wifi = androidx.compose.ui.res.stringResource(io.weave.client.R.string.link_history_wifi)
            val mobile = androidx.compose.ui.res.stringResource(io.weave.client.R.string.link_history_cell)
            expectedScope = androidx.compose.ui.res.stringResource(io.weave.client.R.string.link_history_adjacent_scope)
            expectedForward = androidx.compose.ui.res.stringResource(io.weave.client.R.string.link_history_adjacent_count,
                "$wifi → $mobile", 1, 0, 1, 0)
            expectedReverse = androidx.compose.ui.res.stringResource(io.weave.client.R.string.link_history_adjacent_count,
                "$mobile → $wifi", 1, 1, 0, 0)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LinkHistoryContent(state, enable = {}, clear = { state = state.copy(entries = emptyList()) }, retry = {})
            }
        } }
        compose.waitForIdle()
        compose.onNodeWithTag("link-wifi-mobile").assertTextEquals(expectedForward)
        compose.onNodeWithTag("link-mobile-wifi").assertTextEquals(expectedReverse)
        compose.onNodeWithText(expectedScope).assertExists()
        compose.onNodeWithTag("link-history-clear").performScrollTo().performClick()
        compose.onNodeWithTag("link-wifi-mobile").assertDoesNotExist()
        compose.onNodeWithTag("link-mobile-wifi").assertDoesNotExist()
    }

    @Test fun disabledToPopulatedToClearedToDisabledViaRealControls() {
        val journal = LinkTimeline().apply {
            observe(4, LinkTimeline.Transport.WIFI, LinkTimeline.Validation.YES)
            observe(5, LinkTimeline.Transport.CELLULAR, LinkTimeline.Validation.NO)
        }
        var state by mutableStateOf(LinkHistoryView(loaded = true))
        var clears = 0
        var statusTopPx = 0
        compose.setContent {
            WeaveTheme {
                statusTopPx = WindowInsets.statusBars.getTop(LocalDensity.current)
                // Match WeaveToolScreen's actual shipping status-bar safe area in this
                // standalone screenshot fixture, not the host test Activity's full canvas.
                Column(Modifier.padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                    .verticalScroll(rememberScrollState())) {
                    LinkHistoryContent(state, enable = {
                        state = LinkHistoryView(loaded = true, enabled = it, entries = if (it) journal.entries() else emptyList())
                    }, clear = { clears++; state = state.copy(entries = emptyList()) }, retry = {})
                }
            }
        }
        compose.onNodeWithTag("link-history-toggle").assertIsOff().performClick()
        compose.onNodeWithTag("link-history-toggle").assertIsOn()
        compose.onNodeWithTag("link-history-count-WIFI").assertExists()
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("captureUi") == "true") {
            assertTrue("Link history must not overlap the status bar",
                compose.onNodeWithTag("link-history").fetchSemanticsNode().boundsInRoot.top >= statusTopPx - 0.5f)
            val inst = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            val image = requireNotNull(inst.uiAutomation.takeScreenshot())
            try {
                java.io.File(inst.targetContext.cacheDir, "weave-local-link-history.png").outputStream().use {
                    check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { image.recycle() }
        }
        compose.onNodeWithTag("link-history-clear").performScrollTo().performClick()
        compose.onNodeWithTag("link-history-count-WIFI").assertDoesNotExist()
        compose.onNodeWithTag("link-history-toggle").performScrollTo().performClick().assertIsOff()
        compose.runOnIdle { assertEquals(1, clears) }
    }
}
