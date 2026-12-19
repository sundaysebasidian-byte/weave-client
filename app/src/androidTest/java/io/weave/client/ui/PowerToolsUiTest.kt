package io.weave.client.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.weave.client.routing.*
import io.weave.client.domain.*
import io.weave.client.apps.InstalledApp
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PowerToolsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun packagePlanRequiresExplicitDestinationAndExcludesUnknownApps() {
        val target = RouteTarget(RouteKind.DIRECT, "直连")
        var saved = emptyMap<String, AppRoute?>()
        compose.setContent {
            WeaveTheme {
                AppPlanEditor(emptyList(), listOf(InstalledApp("one.app", "One", "O", 0L)),
                    listOf(target), false, false, {}, emptySet()) { saved = it }
            }
        }
        compose.onNodeWithTag("power-input").performTextInput("one.app\nunknown.app")
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(ctx.getString(io.weave.client.R.string.library_exit)).performClick()
        compose.onNodeWithText(ctx.getString(io.weave.client.R.string.net_direct)).performClick()
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle { assertEquals(setOf("one.app"), saved.keys) }
    }

    @Test fun groupSpansSubscriptionsOnlyAfterReview() {
        val nodes = listOf("a", "b").map { ProxyNode("1", "Tokyo", "JP", it, "HTTP", null) }
        var saved: CustomProxyGroup? = null
        compose.setContent {
            WeaveTheme {
                GroupBuilder(nodes, emptyList(), mapOf("a" to "A", "b" to "B"), emptySet(), false, false, {},
                    SubscriptionHealthState(), {}, {}) { group, _ -> saved = group }
            }
        }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Japan")
        compose.onNodeWithTag("all-members").performScrollTo().performClick()
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        compose.onNodeWithTag("review-group").performClick()
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle { assertEquals(nodes.map { it.groupRef() }, saved?.members) }
    }

    @Test fun invalidBatchCannotCommitAndValidRulesRequireApply() {
        var saved = emptyList<LocalRouteRule>()
        compose.setContent {
            WeaveTheme {
                RuleWorkshop(emptyList(), { _, rules, done -> saved = rules; done(true) }, {})
            }
        }
        val entry = compose.onNodeWithTag("power-input")
        entry.performTextInput("DOMAIN,a.test,Unknown")
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        entry.performTextReplacement("DOMAIN,a.test,DIRECT")
        assertTrue(saved.isEmpty())
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle { assertEquals("a.test", saved.single().value) }
    }
}
