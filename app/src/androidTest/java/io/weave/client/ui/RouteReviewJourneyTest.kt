package io.weave.client.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic presentation fixtures: no VPN, sockets, or external services. */
class RouteReviewJourneyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectingAnExistingGroupSubmitsItsStableId() {
        val group = java.util.UUID.randomUUID().toString()
        var owner: String? = null
        compose.setContent { WeaveTheme {
            LocalRouteRulesDialog(LocalRouteRuleState(), { _, _, _, _ -> error("ordinary action") }, { _, _ -> }, {}, {},
                groups = mapOf(group to "Fixture label"), onGroupAdd = { _, value, id, done ->
                    assertEquals("example.test", value); owner = id; done(true)
                })
        } }
        fun element(label: String): SemanticsNodeInteraction {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
            return compose.onNodeWithText(label)
        }
        element("Fixture label").performClick()
        element("例如 google.com").performTextInput("example.test")
        element("添加规则").performClick()
        compose.runOnIdle { assertEquals(group, owner) }
    }

    @Test fun recommendationDoesNotGuessAtThroughput() {
        val sub = Subscription("sub", "Fixture", 1)
        val node = ProxyNode("id", "Fixture node", "", "sub", "fixture", null)
        val health = SubscriptionHealthState("sub", nodes = listOf(
            NodeHealthSnapshot("Fixture node", "fixture", 15, 3, 3, 2, 0, 21)), checkedAtMillis = System.currentTimeMillis())
        compose.setContent { WeaveTheme { Column { ManualScenarioPanel(sub, listOf(node), health) } } }
        compose.onNodeWithText("手动推荐").performClick()
        compose.onNodeWithText("Fixture node", substring = true).assertExists()
        compose.onNodeWithText("下载").performClick()
        compose.onNodeWithText("缺少实测依据").assertExists()
        compose.onNodeWithText("Fixture node", substring = true).assertDoesNotExist()
    }
}
