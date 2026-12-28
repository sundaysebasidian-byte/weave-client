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
