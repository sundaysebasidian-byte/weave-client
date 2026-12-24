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
        val add = compose.onNodeWithTag("local-rule-add")
        val value = compose.onNodeWithTag("local-rule-value")
        val save = compose.onNodeWithTag("local-rule-save")
        add.performClick()
        value.performTextInput("example.invalid")
        save.performScrollTo().performClick()
        compose.onNodeWithText("阻止").performScrollTo().performClick()
        compose.runOnIdle { pending[0].second(true) }
        save.performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf(LocalRuleAction.DIRECT, LocalRuleAction.REJECT), pending.map { it.first })
            pending[1].second(true)
        }
        // A saved rule closes the sheet, and the next one starts empty.
        save.assertDoesNotExist()
        add.performClick()
        save.performScrollTo().assertIsNotEnabled()
    }
}
