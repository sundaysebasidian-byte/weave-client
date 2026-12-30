package io.weave.client.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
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
        val older = java.time.Instant.parse("2030-04-12T12:00:00Z").epochSecond
        val newer = java.time.Instant.parse("2031-04-12T12:00:00Z").epochSecond
        val row = io.weave.client.routing.RemoteRuleSet(id = "signed-fixture", name = "Signed fixture",
            url = "https://example.invalid/rules", behavior = io.weave.client.routing.RuleSetBehavior.DOMAIN,
            action = io.weave.client.routing.LocalRuleAction.DEFAULT, sha256 = "a".repeat(64), entryCount = 1,
            signedTrust = io.weave.client.routing.SignedRuleTrust("fixture-public-key", 8L, newer),
            activeVerifiedVersion = 6L, activeVerifiedExpiresAt = older)
        val state = mutableStateOf(RuleSetState(sets = listOf(row)))
        data class Labels(val active: String, val highest: String, val expiry: String, val wrongDate: String, val missing: String)
        lateinit var labels: Labels
        compose.setContent { WeaveTheme {
            // Compute expected localized labels using the same actual composition locale, not
            // the instrumentation target Context's potentially different configuration.
            val formatter = java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.SHORT, java.text.DateFormat.SHORT, LocalResources.current.configuration.locales[0],
            )
            val oldDate = formatter.format(java.util.Date(older * 1000))
            val newDate = formatter.format(java.util.Date(newer * 1000))
            val expected = Labels(
                stringResource(io.weave.client.R.string.signed_rule_active_version, 6L),
                stringResource(io.weave.client.R.string.signed_rule_highest_version, 8L),
                stringResource(io.weave.client.R.string.signed_rule_expiration, oldDate),
                newDate, stringResource(io.weave.client.R.string.signed_rule_receipt_missing),
            )
            val wrongActive = stringResource(io.weave.client.R.string.signed_rule_active_version, 8L)
            val wrongHighest = stringResource(io.weave.client.R.string.signed_rule_highest_version, 6L)
            val wrongExpiry = stringResource(io.weave.client.R.string.signed_rule_expiration, newDate)
            check(expected.active != wrongActive && expected.highest != wrongHighest && expected.expiry != wrongExpiry)
            SideEffect { labels = expected }
            RuleSetsScreen(state = state.value, onSave = { _, _ -> }, onRefreshAll = {},
                onAutoRefresh = { _, _ -> }, onRestore = { _, _ -> }, onRotate = { _, _ -> },
                onToggle = { _, _ -> }, onDelete = {}, onDismiss = {})
        } }
        val expected = compose.runOnIdle { labels }
        compose.onNodeWithText("Signed fixture", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        // LiquidGlassPanel is clickable and merges descendants for accessibility. Inspect
        // each actual tagged Text child without changing the shipping accessibility tree.
        val active = compose.onNodeWithTag("signed-rule-active-signed-fixture", useUnmergedTree = true)
        val highest = compose.onNodeWithTag("signed-rule-highest-signed-fixture", useUnmergedTree = true)
        val expiry = compose.onNodeWithTag("signed-rule-expiry-signed-fixture", useUnmergedTree = true)
        active.performScrollTo().assertIsDisplayed().assertTextEquals(expected.active)
        highest.performScrollTo().assertIsDisplayed().assertTextEquals(expected.highest)
        expiry.performScrollTo().assertIsDisplayed().assertTextEquals(expected.expiry)
        compose.onNodeWithText(expected.wrongDate, substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { state.value = RuleSetState(sets = listOf(row.copy(activeVerifiedExpiresAt = null))) }
        expiry.assertDoesNotExist()
        highest.assertDoesNotExist()
        active.performScrollTo().assertIsDisplayed().assertTextEquals(expected.missing)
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
