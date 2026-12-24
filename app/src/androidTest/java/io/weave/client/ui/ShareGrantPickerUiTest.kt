package io.weave.client.ui

import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import io.weave.client.domain.ProxyNode
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Rule
import org.junit.Test

class ShareGrantPickerUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyTheLatestLargeShareGrantQueryHasSelectableNodes() {
        val nodes = List(2_048) { index ->
            val name = when (index) {
                0 -> "Rare Start"
                2_047 -> "Rare End"
                else -> "Fixture $index"
            }
            ProxyNode(index.toString(), name, "", "fixture", "ss", null)
        }
        compose.setContent {
            WeaveTheme {
                ShareGrantDialog("192.0.2.1", nodes, emptyList(), connected = true, onDismiss = {})
            }
        }
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val make = hasText(app.getString(R.string.share_make_code)) and hasClickAction()
        compose.waitUntil("The read-only grant listing has loaded", 10_000) {
            runCatching { compose.onNode(make).assertIsEnabled(); true }.getOrDefault(false)
        }
        compose.onNodeWithTag("share-options").performClick()
        val search = compose.onNode(hasSetTextAction() and hasText("搜索节点"))
        search.performTextReplacement("Rare Start")
        search.performTextReplacement("Rare End")
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        // Both the field and its matching row expose the query text. Only a result is selectable.
        val result = hasText("Rare End") and isSelectable() and hasClickAction()
        compose.waitUntil("Latest search result is shown", 10_000) {
            runCatching { list.performScrollToNode(result); true }.getOrDefault(false)
        }
        compose.onNode(result).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Rare Start").assertDoesNotExist()
        // Do not issue or save a grant or use the network.
    }
}
