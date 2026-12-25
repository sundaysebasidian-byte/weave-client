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
        compose.setContent { StillKeyboard {
            WeaveTheme {
                AppPlanEditor(emptyList(), listOf(InstalledApp("one.app", "One", "O", 0L)),
                    listOf(target), false, false, {}, emptySet()) { saved = it }
            }
        } }
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(ctx.getString(io.weave.client.R.string.power_packages)).performScrollTo().performClick()
        compose.onNodeWithTag("power-input").performTextInput("one.app\nunknown.app")
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        compose.onNodeWithText(ctx.getString(io.weave.client.R.string.library_exit)).performClick()
        compose.onNodeWithText(ctx.getString(io.weave.client.R.string.net_direct)).performClick()
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle { assertEquals(setOf("one.app"), saved.keys) }
    }

    @Test fun appsArePickedByTheirIconsAndMovedTogether() {
        var saved = emptyMap<String, AppRoute?>()
        compose.setContent { StillKeyboard {
            WeaveTheme {
                AppPlanEditor(emptyList(), listOf(InstalledApp("one.app", "One", "O", 0L), InstalledApp("two.app", "Two", "T", 0L)),
                    listOf(RouteTarget(RouteKind.DIRECT, "直连")), false, false, {}, emptySet()) { saved = it }
            }
        } }
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithTag("plan-app-one.app").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        compose.onNodeWithText(ctx.getString(io.weave.client.R.string.library_exit)).performClick()
        compose.onNodeWithText(ctx.getString(io.weave.client.R.string.net_direct)).performClick()
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle { assertEquals(setOf("one.app"), saved.keys) }
    }

    @Test fun groupSpansSubscriptionsOnlyAfterReview() {
        val nodes = listOf("a", "b").map { ProxyNode("1", "Tokyo", "JP", it, "HTTP", null) }
        var saved: CustomProxyGroup? = null
        compose.setContent { StillKeyboard {
            WeaveTheme {
                GroupBuilder(nodes, emptyList(), mapOf("a" to "A", "b" to "B"), emptySet(), false, false, {},
                    SubscriptionHealthState(), {}, {}) { group, _ -> saved = group }
            }
        } }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Japan")
        // Typing brings the keyboard, which may push the row out again while it is being reached.
        compose.waitUntil(10_000) {
            runCatching {
                compose.onNodeWithTag("power-list").performScrollToNode(hasTestTag("all-members"))
                compose.onNodeWithTag("all-members").performClick()
            }.isSuccess
        }
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        compose.onNodeWithTag("review-group").performClick()
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle { assertEquals(nodes.map { it.groupRef() }, saved?.members) }
    }

    @Test fun failedSubscriptionRetriesWithoutReplayingSuccess() {
        val requests = mutableListOf<List<Int>>()
        compose.setContent { StillKeyboard {
            WeaveTheme {
                LinkBatch({}) { rows, status ->
                    requests.add(rows.map { it.number })
                    rows.forEach { status(it.number, it.number == 1 || requests.size > 1) }
                }
            }
        } }
        compose.onNodeWithTag("power-input").performTextInput("https://one.example.org\nhttps://two.example.org")
        repeat(2) { compose.onNodeWithTag("power-apply").performClick() }
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(listOf(1, 2), listOf(2)), requests) }
    }

    @Test fun ruleWorkshopPreservesIndependentDraftsAcrossTabs() {
        val writes = mutableListOf<List<LocalRouteRule>>()
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val rules = "DOMAIN,list.example.test,DIRECT"
        val hosts = "0.0.0.0 hosts.example.test"
        val simulation = "simulation.example.test tcp 443"
        compose.setContent { StillKeyboard {
            WeaveTheme {
                RuleWorkshop(emptyList(), { _, next, done -> writes += next; done(true) }, {})
            }
        } }
        fun select(label: Int) {
            compose.onNodeWithText(ctx.getString(label)).performScrollTo().performClick()
        }
        val entry = compose.onNodeWithTag("power-input")
        entry.performTextReplacement(rules)
        select(io.weave.client.R.string.power_hosts)
        entry.performTextReplacement(hosts)
        select(io.weave.client.R.string.power_simulate)
        entry.performTextReplacement(simulation)

        select(io.weave.client.R.string.power_import)
        entry.assertTextContains(rules)
        select(io.weave.client.R.string.power_hosts)
        entry.assertTextContains(hosts)
        select(io.weave.client.R.string.power_simulate)
        entry.assertTextContains(simulation)
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        compose.runOnIdle { assertTrue(writes.isEmpty()) }

        select(io.weave.client.R.string.power_import)
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle { assertEquals(listOf("list.example.test"), writes.single().map { it.value }) }
    }

    @Test fun connectionUsesAndroidPublicSuffixList() {
        val options = expandedDestinations("api.cdn.example.org:443", "tcp")
        assertEquals(listOf("api.cdn.example.org", "example.org", "api.cdn.example.org:443/tcp"), options.map { it.value })
        assertEquals(LocalRuleType.DOMAIN_SUFFIX, options[1].type)
    }

    @Test fun ruleExchangeWaitsForExitAndShowsConflicts() {
        val base = LocalRouteRule(type = LocalRuleType.DOMAIN_SUFFIX, value = "example.org", action = LocalRuleAction.REJECT)
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        var saved = emptyList<LocalRouteRule>()
        compose.setContent { StillKeyboard {
            WeaveTheme { RuleWorkshop(listOf(base), { _, rules, done -> saved = rules; done(true) }, {}) }
        } }
        compose.onNodeWithText(context.getString(io.weave.client.R.string.rule_exchange)).performScrollTo().performClick()
        compose.onNodeWithTag("power-input").performTextReplacement("$RULE_HEADER\nDOMAIN\tapi.example.org\tFUTURE\t1")
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        val exit = context.getString(io.weave.client.R.string.library_exit)
        val conflict = context.getString(io.weave.client.R.string.rule_conflict, 1)
        compose.onNodeWithTag("power-list").performScrollToNode(hasText(exit))
        compose.onNodeWithText(exit).performClick()
        compose.onNodeWithText("直连").performClick()
        compose.onNodeWithTag("power-list").performScrollToNode(hasText(conflict))
        compose.onNodeWithText(conflict).assertIsDisplayed()
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle {
            assertEquals(2, saved.size)
            assertEquals(LocalRuleAction.DIRECT, saved.last().action)
        }
    }

    @Test fun invalidBatchCannotCommitAndValidRulesRequireApply() {
        var saved = emptyList<LocalRouteRule>()
        compose.setContent { StillKeyboard {
            WeaveTheme {
                RuleWorkshop(emptyList(), { _, rules, done -> saved = rules; done(true) }, {})
            }
        } }
        val entry = compose.onNodeWithTag("power-input")
        entry.performTextInput("DOMAIN,a.test,Unknown")
        compose.onNodeWithTag("power-apply").assertDoesNotExist()
        entry.performTextReplacement("DOMAIN,a.test,DIRECT")
        assertTrue(saved.isEmpty())
        compose.onNodeWithTag("power-apply").performClick()
        compose.runOnIdle { assertEquals("a.test", saved.single().value) }
    }
}
