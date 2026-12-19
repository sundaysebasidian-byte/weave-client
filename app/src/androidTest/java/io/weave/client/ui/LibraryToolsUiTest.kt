package io.weave.client.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import io.weave.client.domain.*
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LibraryToolsUiTest {
    @get:Rule val compose = createComposeRule()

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
