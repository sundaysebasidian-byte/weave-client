package io.weave.client.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.weave.client.routing.LocalRuleAction
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LocalRuleDraftCompletionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun priorSuccessDoesNotClearSameValueWhenPreparingADifferentAction() {
        val pending = mutableListOf<Pair<LocalRuleAction, (Boolean) -> Unit>>()
        compose.setContent { WeaveTheme {
            LocalRouteRulesDialog(LocalRouteRuleState(),
                onAdd = { _, _, action, complete -> pending.add(action to complete) },
                onToggle = { _, _ -> }, onDelete = {}, onDismiss = {},
            )
        } }
        fun element(label: String): SemanticsNodeInteraction {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
            return compose.onNodeWithText(label)
        }
        element("例如 google.com").performTextInput("example.invalid")
        element("添加规则").performClick()
        element("阻止").performClick()
        compose.runOnIdle { pending[0].second(true) }
        element("添加规则").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf(LocalRuleAction.DIRECT, LocalRuleAction.REJECT), pending.map { it.first })
            pending[1].second(true)
        }
        element("添加规则").assertIsNotEnabled()
    }
}
