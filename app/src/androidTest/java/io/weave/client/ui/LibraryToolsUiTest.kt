package io.weave.client.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import io.weave.client.domain.*
import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.CoreConnectionsSnapshot
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LibraryToolsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun groupDrillDownAndReturn() {
        val first = CoreConnection("a", 31, "", "tcp", "first.example", "", emptyList(), 1, 1, "", true)
        val snapshot = CoreConnectionsSnapshot(listOf(first, first.copy(id = "b", uid = 32, destination = "other.example")), 2, 2)
        compose.setContent {
            WeaveTheme {
                ConnectionsScreen(onDismiss = {}, read = { snapshot }, close = { false }, closeAll = { false })
            }
        }
        compose.onNodeWithTag("socket-apps").performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithTag("socket-uid-31").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("socket-uid-31").performClick()
        compose.onNodeWithText("first.example").assertIsDisplayed()
        compose.onNodeWithText("other.example").assertDoesNotExist()
        compose.onNodeWithTag("socket-apps").performClick()
        compose.onNodeWithTag("socket-uid-32").assertIsDisplayed()
    }

    @Test fun filterAndFoldLogWithoutRestarting() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        compose.setContent {
            WeaveTheme {
                LogsScreen(onDismiss = {}) { _, emit ->
                    calls.incrementAndGet()
                    repeat(3) { emit(io.weave.client.core.diagnostics.CoreLogLine("info", "target")) }
                    emit(io.weave.client.core.diagnostics.CoreLogLine("info", "other"))
                    kotlinx.coroutines.awaitCancellation()
                }
            }
        }
        compose.waitUntil(8000) { compose.onAllNodesWithText("INFO  other").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("log-tools").performClick()
        compose.onNodeWithTag("log-query").performTextInput("Target")
        compose.onNodeWithTag("log-fold").performScrollTo().performClick()
        compose.onNodeWithTag("library-apply").performClick()
        compose.onNodeWithText("×3  INFO  target").assertIsDisplayed()
        compose.onNodeWithText("INFO  other").assertDoesNotExist()
        assertEquals(1, calls.get())
    }

    @Test fun confirmMatchingOnly() {
        var selected = emptySet<String>()
        val plan = Subscription("a", "Alpha", 1, quota = SubscriptionQuota(98, 100, null), remote = true)
        compose.setContent {
            WeaveTheme {
                SubscriptionsScreen(
                    listOf(plan, plan.copy(id = "b", name = "Bravo"), plan.copy(id = "c", enabled = false)),
                    emptyList(), {}, {}, {}, SubscriptionRefreshState(), { error("global refresh") }, {},
                    PaddingValues(0.dp), onRefreshMatching = { selected = it },
                )
            }
        }
        compose.onNodeWithTag("plan-tools").performClick()
        compose.onNodeWithTag("library-apply").performClick()
        compose.onNodeWithTag("subscription-search").performTextInput("Alpha")
        compose.onNodeWithTag("plan-refresh").performClick()
        compose.runOnIdle { assertEquals(emptySet<String>(), selected) }
        compose.onNodeWithTag("plan-confirm").performClick()
        compose.runOnIdle { assertEquals(setOf("a"), selected) }
    }
}
