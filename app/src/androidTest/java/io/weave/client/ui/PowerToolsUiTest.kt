package io.weave.client.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.weave.client.routing.*
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PowerToolsUiTest {
    @get:Rule val compose = createComposeRule()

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
