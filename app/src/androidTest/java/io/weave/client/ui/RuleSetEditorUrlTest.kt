package io.weave.client.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.weave.client.R
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.RemoteRuleSet
import io.weave.client.routing.RuleSetBehavior
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RuleSetEditorUrlTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rejectsOverlongAddressWithoutSubmittingATruncatedAddress() {
        val prefix = "https://example.invalid/rules/"
        val boundary = prefix.padEnd(2_048, 'a')
        val submitted = mutableListOf<RemoteRuleSet>()
        lateinit var overlongMessage: String
        compose.setContent { WeaveTheme {
            overlongMessage = LocalContext.current.getString(R.string.rule_set_url_too_long)
            RuleSetEditorDialog(
                initial = RemoteRuleSet(name = "Fixture", url = prefix,
                    behavior = RuleSetBehavior.DOMAIN, action = LocalRuleAction.DEFAULT),
                running = false, onDismiss = {}, onSave = { submitted.add(it) }, onDelete = null,
            )
        } }
        val address = compose.onNodeWithText("HTTPS 地址")
        val save = compose.onNodeWithText("下载并保存")
        address.performTextReplacement(boundary + "b")
        compose.onNodeWithText(compose.runOnIdle { overlongMessage }).assertExists()
        save.assertIsNotEnabled()
        address.performTextReplacement(" " + boundary + " ")
        save.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(boundary), submitted.map { it.url }) }
    }
}
