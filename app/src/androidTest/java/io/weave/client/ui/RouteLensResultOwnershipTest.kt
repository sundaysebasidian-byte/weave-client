package io.weave.client.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Synthetic, disconnected UI fixtures. Never request a live read or start recording. */
class RouteLensResultOwnershipTest {
    @get:Rule val compose = createComposeRule()

    @Test fun changingIpInvalidatesThePreviousExplanationUntilTheNextExplicitRun() {
        compose.setContent {
            WeaveTheme {
                RouteLensDialog(emptyList(), RoutingMode.DIRECT, null, NetworkPreferences(), emptyList(), onDismiss = {})
            }
        }
        val list = compose.onNodeWithTag("route-lens-content")
        val explanation = compose.onNodeWithTag("route-lens-result", useUnmergedTree = true)
        // Use the actual protocol control, not a synthetic free-form text input.
        list.performScrollToKey("lens-transport")
        compose.onNodeWithText("UDP").performClick()
        list.performScrollToKey("lens-run")
        compose.onNodeWithText("解释这条连接").performClick()
        explanation.assertIsDisplayed()
        explanation.assertTextEquals("example.com:443 · UDP")

        list.performScrollToNode(hasTestTag("route-lens-ip"))
        compose.onNodeWithTag("route-lens-ip", useUnmergedTree = true).performTextReplacement("192.0.2.1")
        // Return to the result viewport so an old, merely off-screen card would fail this check.
        list.performScrollToIndex(0)
        explanation.assertDoesNotExist()
        list.performScrollToKey("lens-run")
        compose.onNodeWithText("解释这条连接").performClick()
        explanation.assertIsDisplayed()
    }

    @Test fun errorsAndRepeatedSubmissionsAreBroughtIntoViewAndLiveDataIsSeparate() {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, 1.5f),
                LocalWeaveLanguage provides WeaveLanguage.ENGLISH,
            ) {
                WeaveTheme {
                    RouteLensDialog(emptyList(), RoutingMode.RULE, null, NetworkPreferences(), emptyList(), onDismiss = {})
                }
            }
        }
        val list = compose.onNodeWithTag("route-lens-content")
        compose.onNodeWithTag("trace-actions").assertDoesNotExist()
        list.performScrollToKey("lens-transport")
        compose.onNodeWithTag("route-lens-port").performTextReplacement("65536")
        repeat(2) {
            list.performScrollToKey("lens-run")
            compose.onNodeWithTag("route-lens-run").performClick()
            compose.onNodeWithTag("route-lens-error").assertIsDisplayed()
        }
        list.performScrollToKey("lens-live-entry")
        compose.onNodeWithTag("route-lens-open-live").performClick()
        compose.onNodeWithTag("route-lens-live").assertIsDisplayed()
        list.assertDoesNotExist()
        compose.onNodeWithTag("route-lens-back").performClick()
        list.performScrollToKey("lens-transport")
        compose.onNodeWithTag("route-lens-port").assertTextContains("65536").performTextReplacement("443")
        list.performScrollToKey("lens-run")
        compose.onNodeWithTag("route-lens-run").performClick()
        compose.onNodeWithTag("route-lens-error").assertDoesNotExist()
        compose.onNodeWithTag("route-lens-result", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun evenTheLastLiveActionFitsANarrowEnglishDialogWithLargeText() {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, 1.5f),
                LocalWeaveLanguage provides WeaveLanguage.ENGLISH,
            ) {
                WeaveTheme {
                    Column(Modifier.requiredWidth(220.dp).verticalScroll(rememberScrollState())) {
                        ConnectionTracePanel(emptyList(), RoutingMode.RULE, null) {}
                    }
                }
            }
        }
        for (label in listOf("Start recording", "Refresh records", "Clear records")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            val layout = layouts.single()
            assertFalse("$label overflows at ${layout.size}, width=${layout.didOverflowWidth}, height=${layout.didOverflowHeight}",
                layout.hasVisualOverflow)
        }
    }
}
