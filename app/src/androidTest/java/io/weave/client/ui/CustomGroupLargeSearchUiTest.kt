package io.weave.client.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CustomGroupLargeSearchUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyLatestLargeCatalogQueryOwnsSelectableRows() {
        val nodes = List(1024) { i ->
            val label = when (i) { 0 -> "Rare A"; 1023 -> "Rare Z"; else -> "Example $i" }
            ProxyNode("$i", label, "", "p", "ss", null)
        }
        compose.setContent {
            WeaveTheme {
                CustomGroupsScreen(emptyList(), listOf(Subscription("p", "Fixture", nodes.size)), nodes, "fixture",
                    onSave = { _, _, _ -> error("Must not save") },
                    onDelete = { _, _ -> error("Must not delete") },
                    onDismiss = {})
            }
        }
        compose.onNodeWithTag("add-custom-group").performClick()
        val list = compose.onNodeWithTag("custom-group-draft-list")
        list.performScrollToNode(hasTestTag("custom-group-node-search"))
        compose.onNodeWithTag("custom-group-node-search").performTextReplacement("Rare A")
        compose.onNodeWithTag("custom-group-node-search").performTextReplacement("Rare Z")
        compose.waitUntil(5_000) {
            runCatching { list.performScrollToNode(hasText("Rare Z")); true }.getOrDefault(false)
        }
        compose.onNodeWithText("Rare Z").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Rare A").fetchSemanticsNodes().isEmpty())
    }
}
