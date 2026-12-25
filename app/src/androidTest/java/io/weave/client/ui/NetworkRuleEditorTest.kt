package io.weave.client.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.NetworkPreferences
import io.weave.client.routing.AppDomainRule
import io.weave.client.routing.DestinationAction
import io.weave.client.routing.DnsOverride
import io.weave.client.routing.NetworkProfiles
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NetworkRuleEditorTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = compose.onNodeWithText(context.getString(id))
    private val editor get() = compose.onNode(hasSetTextAction())
    private val app = InstalledApp("org.fixture.reader", "Fixture reader", "F", 0L)
    private val choices = NetworkChoices(listOf(app), emptyList(), emptySet(), false)

    @Test fun temporaryDomainUsesSelectedExpiryAndShowsRemainingTime() {
        val draft = mutableStateOf(NetworkProfiles())
        compose.setContent {
            WeaveTheme { AppExceptions(choices, draft.value) { draft.value = it } }
        }
        text(R.string.rule_any_app).performScrollTo().performClick()
        editor.performTextInput("api.example.org")
        text(R.string.rule_hour).performScrollTo().performClick()
        compose.onNodeWithTag("app-rule-apply").performScrollTo().performClick()
        compose.runOnIdle {
            val rule = draft.value.appRules.single()
            assertEquals("", rule.app)
            assertEquals("api.example.org", rule.domain)
            assertEquals(3_600_000L, rule.until - requireNotNull(rule.created).wall)
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("api.example.org", substring = true))
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("rule-remaining").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("rule-remaining").performScrollTo().assertIsDisplayed()
    }

    @Test fun fullAppListCanReplaceTheExactKeyButCannotAppend() {
        val rules = List(256) { AppDomainRule(app.packageName, "host$it.test", DestinationAction.REJECT) }
        val draft = mutableStateOf(NetworkProfiles(appRules = rules))
        compose.setContent {
            WeaveTheme {
                AppExceptions(choices, draft.value) { draft.value = it }
            }
        }
        val visible = compose.onAllNodesWithText(context.getString(R.string.net_delete)).fetchSemanticsNodes()
        assertTrue(visible.size < rules.size)
        editor.performTextInput("reader")
        compose.onNodeWithText(app.packageName).performClick()
        text(R.string.net_reselect).assertExists()
        editor.performTextInput("new.test")
        val save = compose.onNodeWithTag("app-rule-apply")
        save.assertIsNotEnabled().performScrollTo()
        compose.onNodeWithText(context.getString(R.string.net_rules_full, 256)).assertIsDisplayed()
        editor.performTextReplacement("+.HOST12.TEST.")
        text(R.string.net_wifi).performScrollTo().performClick()
        save.assertIsNotEnabled()
        text(R.string.net_any).performClick()
        save.assertTextEquals(context.getString(R.string.net_replace)).assertIsEnabled().performScrollTo().performClick()
        compose.runOnIdle {
            val next = draft.value.appRules
            assertEquals(256, next.size)
            assertEquals(rules[12].copy(action = DestinationAction.DEFAULT), next[12])
            assertEquals(rules - rules[12], next.filterNot { it.domain == "host12.test" })
        }
    }

    @Test fun fullDnsListCanReplaceOnlyAnExistingDomain() {
        val rules = List(64) { DnsOverride("host$it.test", DnsProfile.PRIVACY, false) }
        val draft = mutableStateOf(NetworkProfiles(dns = rules))
        compose.setContent {
            WeaveTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ResolverRules(draft.value) { draft.value = it }
                }
            }
        }
        text(R.string.net_real).performClick().assertIsOn()
        editor.performTextInput("new.test")
        val save = compose.onNodeWithTag("dns-rule-apply")
        save.assertIsNotEnabled()
        editor.performTextReplacement(".HOST63.TEST.")
        save.assertTextEquals(context.getString(R.string.net_replace)).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(rules.dropLast(1) + DnsOverride("host63.test", null, true), draft.value.dns)
        }
    }

    @Test fun longPasteCannotCreateARuleForADifferentDomain() {
        val valid = List(4) { "a".repeat(if (it == 3) 61 else 63) }.joinToString(".")
        compose.setContent {
            WeaveTheme {
                Column { ResolverRules(NetworkProfiles()) { error("Unexpected save") } }
            }
        }
        text(R.string.net_real).performClick().assertIsOn()
        editor.performTextInput("$valid.invalid")
        val save = compose.onNodeWithTag("dns-rule-apply")
        save.assertIsNotEnabled()
        editor.assertTextContains("$valid.invalid")
        text(R.string.net_invalid_domain).assertExists()
        editor.performTextReplacement(valid)
        save.assertIsEnabled()
        text(R.string.net_invalid_domain).assertDoesNotExist()
    }

    @Test fun longProbeUrlCannotSaveItsValidPrefix() {
        compose.setContent { WeaveTheme { NetworkProfilesScreen(NetworkPreferences()) {} } }
        compose.waitUntil(12_000) { compose.onAllNodesWithTag("network-pages").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("network-page-3").performClick()
        val field = compose.onNode(hasSetTextAction() and hasText(context.getString(R.string.net_url)))
        val valid = "https://example.org/".padEnd(256, 'x')
        field.performTextReplacement(valid + "tail")
        val save = compose.onNodeWithTag("profile-save")
        save.assertIsNotEnabled()
        field.assertTextContains(valid + "tail")
        text(R.string.net_invalid_url).assertExists()
        compose.onNodeWithTag("network-page-0").performClick().assertIsSelected()
        save.assertIsNotEnabled()
        compose.onNode(hasText(context.getString(R.string.net_invalid_url)) and !hasSetTextAction())
            .assertIsDisplayed().performClick()
        compose.onNodeWithTag("network-page-3").assertIsSelected()
        field.performTextReplacement(valid)
        save.assertIsEnabled()
        text(R.string.net_invalid_url).assertDoesNotExist()
    }
}
