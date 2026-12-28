package io.weave.client.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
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

    @Test fun liveFilterPreviewsOnlyCurrentMatchesBeforeAllowingSave() {
        val nodes = List(1024) { i -> ProxyNode(i.toString(), if (i == 1023) "Only Z" else "Shared $i",
            "", if (i == 0) "other" else "p", "ss", null) }
        compose.setContent { WeaveTheme {
            CustomGroupsScreen(emptyList(), listOf(Subscription("p", "Fixture", 1023)), nodes, "fixture",
                onSave = { _, _, _ -> error("Preview must not save") },
                onDelete = { _, _ -> error("Must not delete") }, onDismiss = {})
        } }
        compose.onNodeWithTag("add-custom-group").performClick()
        compose.onNodeWithTag("custom-group-name").performTextReplacement("Preview")
        val list = compose.onNodeWithTag("custom-group-draft-list")
        list.performScrollToNode(hasTestTag("group-mode-FILTER"))
        compose.onNodeWithTag("group-mode-FILTER").performClick()
        val examples = compose.onNodeWithTag("group-filter-examples")
        compose.waitUntil(5_000) { runCatching { examples.assertTextEquals("Shared 1 · Shared 2 · Shared 3"); true }.getOrDefault(false) }
        compose.onNodeWithTag("save-custom-group").assertIsNotEnabled()
        list.performScrollToNode(hasTestTag("group-filter-include"))
        compose.onNodeWithTag("group-filter-include").performTextReplacement("Only Z")
        compose.waitUntil(5_000) { runCatching { examples.assertTextEquals("Only Z"); true }.getOrDefault(false) }
        compose.onNodeWithTag("save-custom-group").assertIsEnabled()
    }

    @Test fun overlongFilterPasteCannotEnableSavingTheTruncatedPrefix() {
        val prefix="x".repeat(64)
        val nodes=listOf(ProxyNode("n",prefix+"wrong","","p","ss",null))
        compose.setContent { WeaveTheme {
            CustomGroupsScreen(emptyList(),listOf(Subscription("p","Fixture",1)),nodes,"fixture",
                onSave={_,_,_->error("Must not save a truncated filter")},
                onDelete={_,_->error("Must not delete")},onDismiss={})
        } }
        compose.onNodeWithTag("add-custom-group").performClick()
        compose.onNodeWithTag("custom-group-name").performTextReplacement("Preview")
        val list=compose.onNodeWithTag("custom-group-draft-list")
        list.performScrollToNode(hasTestTag("group-mode-FILTER"))
        compose.onNodeWithTag("group-mode-FILTER").performClick()
        list.performScrollToNode(hasTestTag("group-filter-include"))
        compose.onNodeWithTag("group-filter-include").performTextReplacement(prefix+"tail")
        compose.onNodeWithText("65/64").assertExists()
        compose.onNodeWithTag("save-custom-group").assertIsNotEnabled()
        compose.onNodeWithTag("group-filter-include").performTextReplacement(prefix)
        compose.waitUntil(5_000){ runCatching { compose.onNodeWithTag("save-custom-group").assertIsEnabled();true }.getOrDefault(false) }
    }
}
