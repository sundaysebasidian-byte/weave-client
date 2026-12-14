package io.weave.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.SessionTraffic
import io.weave.client.domain.WeaveLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SessionTrafficRingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun totalFollowsTheTunnelAndTheBreakdownTracksBothDirections() {
        val sample = HomeFixtures.byName("connected-verified")
        val state = mutableStateOf(sample.state)
        compose.setContent {
            FixtureShell(WeaveLanguage.ENGLISH) {
                HomeFixtureBody(HomeFixtures.Case("traffic", state.value))
            }
        }
        val ring = compose.onNodeWithTag("home-session-total")
        ring.assertDoesNotExist()
        val before = compose.onNodeWithTag("home-hero").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { state.value = sample.state.copy(sessionTraffic = SessionTraffic(0, 0)) }
        ring.assertHasClickAction().assertContentDescriptionContains("Session total 0 B")
        compose.runOnIdle { state.value = sample.state.copy(sessionTraffic = SessionTraffic(524288, 1048576)) }
        ring.assertContentDescriptionContains("Session total 1.5 MB").performClick()
        compose.onNodeWithTag("session-breakdown").assertIsDisplayed()
        compose.onNodeWithText("512 KB", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("1.0 MB", useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasText("Download") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("Download 67%").assertIsDisplayed()
        compose.onNode(hasText("Upload") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("Upload 33%").assertIsDisplayed()
        compose.onNode(hasText("Upload") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("1.5 MB").assertIsDisplayed()
        compose.runOnIdle { state.value = sample.state.copy(sessionTraffic = SessionTraffic(524288, 2097152)) }
        compose.onNodeWithText("2.0 MB", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").assertHasClickAction().performClick()
        compose.onNodeWithTag("session-breakdown").assertDoesNotExist()
        ring.performClick()
        compose.onNodeWithTag("session-breakdown").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(connectionState = ConnectionState.DISCONNECTED) }
        compose.onNodeWithTag("session-breakdown").assertDoesNotExist()
        ring.assertDoesNotExist()
        assertEquals(before, compose.onNodeWithTag("home-hero").fetchSemanticsNode().boundsInRoot)
    }

    @Test fun ringAndHeadingFitNarrowPhonesAtLargeFontScales() {
        val width = mutableStateOf(320)
        val scale = mutableStateOf(1f)
        val language = mutableStateOf(WeaveLanguage.SIMPLIFIED_CHINESE)
        val state = HomeFixtures.byName("connected-verified").state.copy(sessionTraffic = SessionTraffic(0, Long.MAX_VALUE))
        compose.setContent {
            FixtureShell(language.value, scale.value) {
                Box(Modifier.requiredWidth(width.value.dp)) {
                    HomeFixtureBody(HomeFixtures.Case("max", state))
                }
            }
        }
        for (w in listOf(320, 411)) for (s in listOf(1f, 1.3f, 2f)) for (lang in WeaveLanguage.entries) {
            compose.runOnIdle { width.value = w; scale.value = s; language.value = lang }
            val ring = compose.onNodeWithTag("home-session-total").assertIsDisplayed()
            ring.assertContentDescriptionContains("8192 PB", substring = true)
            val bounds = ring.fetchSemanticsNode().boundsInRoot
            val title = compose.onNodeWithText(localizeWeaveText("已连接", lang), useUnmergedTree = true)
            val heading = title.fetchSemanticsNode().boundsInRoot
            assertFalse("Overlapping heading and ring at $w/$s/$lang", bounds.overlaps(heading))
            val numbers = compose.onAllNodesWithText("8192", useUnmergedTree = true).fetchSemanticsNodes()
            if (lang == WeaveLanguage.SIMPLIFIED_CHINESE && s == 1f) assertEquals(1, numbers.size)
            for (number in numbers) {
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(number.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                val result = layouts.single()
                assertFalse("Overflow at $w/$s/$lang ${result.size}", result.hasVisualOverflow)
                assertFalse(result.isLineEllipsized(0))
            }
        }
    }
}
