package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.engine.ConfigOverrideStore
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.StrategyScope
import io.weave.client.domain.WeaveLanguage
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType
import io.weave.client.routing.ServiceCatalog
import io.weave.client.routing.ServiceCategory
import io.weave.client.routing.ServiceExits
import io.weave.client.ui.theme.WeaveTheme
import io.weave.client.watchdogMillis
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RoutingExtrasUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val timeout = watchdogMillis(local = 5_000, hosted = 60_000)

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) { WeaveTheme { content() } }
    }
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun waitForTag(tag: String) = compose.waitUntil(timeout) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(text: String) = compose.waitUntil(timeout) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    /** A small screen composes only the rows it shows. */
    private fun reveal(tag: String) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))

    private class Services : ServiceRouteSource {
        @Volatile var exits: ServiceExits = emptyMap()
        @Volatile var downloaded = false
        @Volatile var broken = false
        private val lists = ServiceCatalog.of(
            "2027-01-02", ServiceCategory.entries.associateWith { listOf("+.${it.id}.example", "+.shared.example") },
            ServiceCategory.entries.associateWith { listOf("192.0.2.0/24") },
        )
        private val rules = listOf(LocalRouteRule(type = LocalRuleType.DOMAIN, value = "games.example", action = LocalRuleAction.REJECT))
        override suspend fun load() = ServiceRoutes(exits, lists, downloaded, rules, custom)
        private var custom = emptyList<io.weave.client.routing.CustomService>()
        override suspend fun setCustom(expected: List<io.weave.client.routing.CustomService>, next: List<io.weave.client.routing.CustomService>) {
            check(custom == expected)
            custom = next
        }
        override suspend fun setExit(category: ServiceCategory, target: RouteTarget?) {
            exits = if (target == null) exits - category else exits + (category to target)
        }
        override suspend fun update() { if (broken) throw IOException("fixture"); downloaded = true }
        override suspend fun rollBack() { downloaded = false }
    }

    @Test fun customServiceCanBeAddedAndFoundWithoutDownloading() {
        val source = Services()
        show { ServiceRoutesScreen(source, true, {}) { _, _, _, _ -> } }
        waitForTag("service-host")
        compose.onNodeWithTag("service-add").performClick()
        compose.onNodeWithTag("service-name").performTextReplacement("Example")
        compose.onNodeWithTag("service-entries").performTextReplacement("example.org\n192.0.2.0/24")
        compose.onNodeWithText("保存").performClick()
        waitForTag("service-host")
        compose.onNodeWithTag("service-host").performTextReplacement("api.example.org")
        waitForText("Example · example.org")
        assertTrue(!source.downloaded)
    }

    @Test fun aServiceGetsItsExitAndShowsWhatOverridesIt() {
        val source = Services()
        source.exits = mapOf(ServiceCategory.AI to RouteTarget(RouteKind.BLOCK, ""))
        show {
            ServiceRoutesScreen(source, rulesActive = false, onDismiss = {}) { _, key, selected, done ->
                LaunchedEffect(key) { done(true, if (selected == null) RouteTarget(RouteKind.FIXED, "Fixture node", "s", "n") else null) }
            }
        }
        waitForTag("service-host")
        compose.onNodeWithText(text(R.string.svc_rule_mode)).assertExists()
        reveal("service-games")
        compose.onNodeWithText(text(R.string.svc_games)).performClick()
        waitForText("Fixture node")
        assertEquals("n", source.exits.getValue(ServiceCategory.GAMES).nodeId)
        waitForText(text(R.string.svc_conflict, text(R.string.svc_ai), 1, "shared.example"))
        reveal("service-games")
        compose.onNodeWithText(text(R.string.svc_conflict, text(R.string.svc_local_rules), 1, "games.example")).assertExists()
        compose.onNodeWithText(text(R.string.svc_games)).performClick()
        compose.waitUntil(timeout) { ServiceCategory.GAMES !in source.exits }
    }

    @Test fun aDomainIsLookedUpAndListsAreUpdatedAndRolledBack() {
        val source = Services()
        source.exits = mapOf(ServiceCategory.STREAMING to RouteTarget(RouteKind.DIRECT, ""))
        show { ServiceRoutesScreen(source, rulesActive = true, onDismiss = {}) { _, _, _, _ -> } }
        waitForTag("service-host")
        compose.onNodeWithTag("service-host").performTextReplacement("cdn.shared.example")
        // AI is listed first but has no exit, so streaming decides.
        waitForText("${text(R.string.svc_streaming)} · +.shared.example")
        compose.onNodeWithTag("service-host").performTextReplacement("unlisted.example")
        waitForText(text(R.string.svc_no_match))
        assertTrue(compose.onAllNodesWithTag("service-roll-back").fetchSemanticsNodes().isEmpty())
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("service-update"))
        compose.onNodeWithTag("service-update").performClick()
        // The new row lands below the button, out of view while the keyboard is open.
        compose.waitUntil(timeout) {
            runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("service-roll-back")) }.isSuccess
        }
        source.broken = true
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("service-update"))
        compose.onNodeWithTag("service-update").performClick()
        waitForText(text(R.string.svc_update_failed))
        // The message takes room above the list, and with a keyboard open the last row leaves the view.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("service-roll-back"))
        compose.onNodeWithTag("service-roll-back").performClick()
        compose.waitUntil(timeout) { compose.onAllNodesWithTag("service-roll-back").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun duplicatesAreListedBeforeTheyAreMerged() {
        var merged = false
        show {
            DuplicateNodesScreen(StrategyScope.PER_SUBSCRIPTION, false, { merged = it },
                { listOf(DuplicateRow("First list", "Alpha", "Second list", "Beta")) }) {}
        }
        waitForText("Beta · Second list")
        compose.onNodeWithText("Alpha · First list", substring = true).assertExists()
        compose.onNodeWithText(text(R.string.dup_scope)).assertExists()
        compose.onNode(isToggleable()).performClick()
        assertTrue(merged)
    }

    private class Overrides(@Volatile var saved: ConfigOverrideStore.Saved? = null) : OverrideSource {
        override suspend fun load() = saved
        override suspend fun save(value: ConfigOverrideStore.Saved) { saved = value }
    }

    @Test fun anOverrideIsCheckedBeforeItCanBeSaved() {
        val source = Overrides()
        show { ConfigOverrideScreen(source) {} }
        waitForTag("override-text")
        compose.onNodeWithTag("override-text").performTextReplacement("rules: ['PROCESS-NAME,x,DIRECT']")
        compose.onNodeWithTag("override-preview").performClick()
        waitForTag("override-problem")
        assertEquals(null, source.saved)
        val good = "tun: {enable: false}\nrules: ['DOMAIN,a.example,DIRECT']"
        compose.onNodeWithTag("override-text").performTextReplacement(good)
        compose.onNodeWithTag("override-preview").performClick()
        waitForTag("override-ignored")
        compose.onNodeWithText("tun").assertExists()
        compose.onNodeWithTag("override-save").performClick()
        compose.waitUntil(timeout) { source.saved == ConfigOverrideStore.Saved(good, true) }
        compose.onNodeWithTag("override-preview").assertIsNotEnabled()
    }

    @Test fun aBrokenOverrideCanStillBeTurnedOffOrRemoved() {
        val broken = "rules: ['NONSENSE']"
        val source = Overrides(ConfigOverrideStore.Saved(broken, true))
        show { ConfigOverrideScreen(source) {} }
        waitForTag("override-text")
        compose.onNode(isToggleable()).performClick()
        compose.onNodeWithTag("override-save").performClick()
        compose.waitUntil(timeout) { source.saved == ConfigOverrideStore.Saved(broken, false) }
        compose.onNodeWithTag("override-text").performTextReplacement("")
        compose.onNodeWithTag("override-save").performClick()
        compose.waitUntil(timeout) { source.saved?.text == "" }
    }

    @Test fun anOpenVpnFileAsksForItsAccount() {
        var account: Pair<String, String>? = null
        show { OpenVpnAccountDialog({}) { user, password -> account = user to password } }
        waitForTag("ovpn-import")
        compose.onNodeWithTag("ovpn-import").assertIsNotEnabled()
        compose.onNodeWithTag("ovpn-user").performTextReplacement("fixture")
        compose.onNodeWithTag("ovpn-password").performTextReplacement("made-up")
        compose.onNodeWithTag("ovpn-import").performClick()
        assertEquals("fixture" to "made-up", account)
    }
}
