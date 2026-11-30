package io.weave.client.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.weave.client.subscription.ManualBatchRow
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ManualBatchDialogTest {
    @get:Rule val compose = createComposeRule()
    @Test fun selectedRowsAndOnlyExplicitTagChangesReachSave() {
        val rows = listOf(ManualBatchRow("a", "na", "Alpha", "Home", "g1", "epoch", 0),
            ManualBatchRow("b", "nb", "Beta", null, "g2", "epoch", 0))
        val writes = mutableListOf<List<Any?>>()
        compose.setContent { WeaveTheme {
            ManualBatchDialog({ rows }, { selection, prefix, setTag, tag ->
                writes += listOf(selection.map { it.nodeId }, prefix, setTag, tag)
            }, {})
        } }
        compose.onNodeWithTag("manual-batch-save").assertIsNotEnabled()
        compose.onNodeWithTag("manual-batch-row-b").performScrollTo().performClick()
        compose.onNodeWithTag("manual-batch-save").assertIsNotEnabled()
        compose.onNodeWithTag("manual-batch-prefix").performTextInput("Desk")
        compose.onNodeWithText("Beta → Desk 01").performScrollTo().assertExists()
        compose.onNodeWithTag("manual-batch-save").performClick()
        compose.runOnIdle { assertEquals(listOf(listOf(listOf("nb"), "Desk", false, null)), writes) }
    }
}
