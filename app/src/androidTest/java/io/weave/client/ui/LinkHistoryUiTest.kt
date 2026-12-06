package io.weave.client.ui

import androidx.compose.foundation.layout.Column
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

    @Test fun disabledToPopulatedToClearedToDisabledViaRealControls() {
        val journal = LinkTimeline().apply {
            observe(4, LinkTimeline.Transport.WIFI, LinkTimeline.Validation.YES)
            observe(5, LinkTimeline.Transport.CELLULAR, LinkTimeline.Validation.NO)
        }
        var state by mutableStateOf(LinkHistoryView(loaded = true))
        var clears = 0
        compose.setContent {
            WeaveTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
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
