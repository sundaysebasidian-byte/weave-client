package io.weave.client.ui

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RoutingMode
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Rule
import org.junit.Test

/** Production local explanation UI only: no service, permission or network operation. */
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
        list.performScrollToIndex(5)
        compose.onNodeWithText("UDP").performClick()
        list.performScrollToIndex(6) // The evaluate button is the last form row.
        compose.onNodeWithText("解释这条连接").performClick()
        list.performScrollToNode(hasTestTag("route-lens-result"))
        explanation.assertIsDisplayed()
        explanation.assertTextEquals("example.com:443 · UDP")

        list.performScrollToNode(hasTestTag("route-lens-ip"))
        compose.onNodeWithTag("route-lens-ip", useUnmergedTree = true).performTextReplacement("192.0.2.1")
        // Return to the result viewport so an old, merely off-screen card would fail this check.
        list.performScrollToIndex(6)
        explanation.assertDoesNotExist()
        compose.onNodeWithText("解释这条连接").performClick()
        list.performScrollToNode(hasTestTag("route-lens-result"))
        explanation.assertIsDisplayed()
    }
}
