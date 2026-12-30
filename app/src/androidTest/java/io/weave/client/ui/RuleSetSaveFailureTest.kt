package io.weave.client.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Rule
import org.junit.Test

class RuleSetSaveFailureTest {
    @get:Rule val compose = createComposeRule()

    @Test fun failedDownloadKeepsTheTypedSetUntilItIsSaved() {
        val state = mutableStateOf(RuleSetState())
        var finish: ((Boolean) -> Unit)? = null
        compose.setContent { WeaveTheme {
            RuleSetsScreen(
                state = state.value,
                onSave = { _, done -> finish = done },
                onRefreshAll = {}, onAutoRefresh = { _, _ -> }, onRestore = { _, _ -> }, onRotate = { _, _ -> },
                onToggle = { _, _ -> }, onDelete = {}, onDismiss = {},
            )
        } }
        val address = "https://example.invalid/rules"
        compose.onNodeWithContentDescription("添加规则集").performClick()
        compose.onNodeWithText("名称").performTextInput("Fixture")
        compose.onNodeWithText("HTTPS 地址").performTextInput(address)
        compose.onNodeWithText("下载并保存").performClick()
        compose.runOnIdle {
            state.value = RuleSetState(error = "规则集没有有效条目")
            checkNotNull(finish)(false)
        }
        compose.onNodeWithText("Fixture").assertExists()
        compose.onNodeWithText(address).assertExists()

        compose.onNodeWithText("下载并保存").performClick()
        compose.runOnIdle {
            state.value = RuleSetState()
            checkNotNull(finish)(true)
        }
        compose.onNodeWithText("下载并保存").assertDoesNotExist()
    }

    @Test fun signedRuleCardShowsStoredActiveVersionAndItsOwnExpiryAfterRestore() {
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val older = java.time.Instant.parse("2030-04-12T12:00:00Z").epochSecond
        val newer = java.time.Instant.parse("2031-04-12T12:00:00Z").epochSecond
        val row = io.weave.client.routing.RemoteRuleSet(id = "signed-fixture", name = "Signed fixture",
            url = "https://example.invalid/rules", behavior = io.weave.client.routing.RuleSetBehavior.DOMAIN,
            action = io.weave.client.routing.LocalRuleAction.DEFAULT, sha256 = "a".repeat(64), entryCount = 1,
            signedTrust = io.weave.client.routing.SignedRuleTrust("fixture-public-key", 8L, newer),
            activeVerifiedVersion = 6L, activeVerifiedExpiresAt = older)
        val state = mutableStateOf(RuleSetState(sets = listOf(row)))
        compose.setContent { WeaveTheme {
            RuleSetsScreen(state = state.value, onSave = { _, _ -> }, onRefreshAll = {},
                onAutoRefresh = { _, _ -> }, onRestore = { _, _ -> }, onRotate = { _, _ -> },
                onToggle = { _, _ -> }, onDelete = {}, onDismiss = {})
        } }
        compose.onNodeWithTag("signed-rule-active-signed-fixture").assertTextContains("v6", substring = true)
        compose.onNodeWithTag("signed-rule-highest-signed-fixture").assertTextContains("v8", substring = true)
        val formatter = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT,
            ctx.resources.configuration.locales[0])
        val oldDate = formatter.format(java.util.Date(older * 1000))
        val newDate = formatter.format(java.util.Date(newer * 1000))
        compose.onNodeWithTag("signed-rule-expiry-signed-fixture").assertTextContains(oldDate, substring = true)
        compose.onNodeWithText(newDate, substring = true).assertDoesNotExist()
        compose.runOnIdle { state.value = RuleSetState(sets = listOf(row.copy(activeVerifiedExpiresAt = null))) }
        compose.onNodeWithTag("signed-rule-expiry-signed-fixture").assertDoesNotExist()
        compose.onNodeWithTag("signed-rule-active-signed-fixture").assertTextEquals(ctx.getString(io.weave.client.R.string.signed_rule_receipt_missing))
    }

    @Test fun oldSaveCannotCloseReopenedEditorForTheSameSet() {
        val initial = io.weave.client.routing.RemoteRuleSet(
            id = "fixture", name = "Fixture set", url = "https://example.invalid/rules",
            behavior = io.weave.client.routing.RuleSetBehavior.DOMAIN,
            action = io.weave.client.routing.LocalRuleAction.DEFAULT,
        )
        val state = mutableStateOf(RuleSetState(sets=listOf(initial)))
        var finish: ((Boolean)->Unit)? = null
        compose.setContent { WeaveTheme {
            RuleSetsScreen(state=state.value,onSave={_,done->
                finish=done; state.value=state.value.copy(running=true)
            },onRefreshAll={}, onAutoRefresh={_,_->}, onRestore={_,_->},onRotate={_,_->},
                onToggle={_,_->},onDelete={},onDismiss={})
        } }
        compose.onNodeWithText("Fixture set").performClick()
        compose.onNodeWithText("名称").performTextReplacement("First draft")
        compose.onNodeWithText("下载并保存").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("Fixture set").performClick()
        compose.onNodeWithText("名称").performTextReplacement("Second draft")
        compose.runOnIdle {
            state.value=state.value.copy(running=false)
            checkNotNull(finish)(true)
        }
        compose.onNodeWithText("Second draft").assertExists()
        compose.onNodeWithText("下载并保存").assertExists()
    }
}
