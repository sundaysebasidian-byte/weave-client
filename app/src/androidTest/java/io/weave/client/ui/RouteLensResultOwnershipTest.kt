package io.weave.client.ui

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.weave.client.apps.ConnectionOwner
import io.weave.client.apps.InstalledApp
import io.weave.client.core.diagnostics.AppConnectionTrace
import io.weave.client.domain.AppRoute
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RetainedConfiguration
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Synthetic, disconnected UI fixtures. Never request a live read or start recording. */
class RouteLensResultOwnershipTest {
    @get:Rule val compose = createComposeRule()

    private fun run(list: SemanticsNodeInteraction) {
        // A keyboard still opening for another field pulls that field back into view.
        compose.waitUntil(5_000) {
            list.performScrollToKey("lens-domain")
            compose.onAllNodesWithTag("route-lens-run").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("route-lens-run").performClick()
    }

    @Test fun changingIpInvalidatesThePreviousExplanationUntilTheNextExplicitRun() {
        compose.setContent {
            WeaveTheme {
                RouteLensDialog(emptyList(), RoutingMode.DIRECT, null, NetworkPreferences(), emptyList(), onDismiss = {})
            }
        }
        val list = compose.onNodeWithTag("route-lens-content")
        val explanation = compose.onNodeWithTag("route-lens-result", useUnmergedTree = true)
        // Use the actual protocol control, not a synthetic free-form text input.
        compose.onNodeWithTag("route-lens-more").performClick()
        list.performScrollToKey("lens-transport")
        compose.onNodeWithText("UDP").performClick()
        run(list)
        explanation.assertIsDisplayed()
        explanation.assertTextEquals("example.com:443 · UDP")

        list.performScrollToNode(hasTestTag("route-lens-ip"))
        compose.onNodeWithTag("route-lens-ip", useUnmergedTree = true).performTextReplacement("192.0.2.1")
        // Return to the result viewport so an old, merely off-screen card would fail this check.
        list.performScrollToKey("lens-feedback")
        explanation.assertDoesNotExist()
        run(list)
        // The keyboard opened by the edit above may still be on its way.
        compose.waitUntil(5_000) { runCatching { explanation.assertIsDisplayed() }.isSuccess }
    }

    @Test fun errorsAndRepeatedSubmissionsAreBroughtIntoViewAndLiveDataIsSeparate() {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, 1.5f),
                LocalWeaveLanguage provides WeaveLanguage.ENGLISH,
            ) {
                WeaveTheme {
                    RouteLensDialog(emptyList(), RoutingMode.RULE, null, NetworkPreferences(), emptyList(), onDismiss = {})
                }
            }
        }
        val list = compose.onNodeWithTag("route-lens-content")
        compose.onNodeWithTag("trace-actions").assertDoesNotExist()
        compose.onNodeWithTag("route-lens-more").performClick()
        list.performScrollToKey("lens-transport")
        compose.onNodeWithTag("route-lens-port").performTextReplacement("65536")
        repeat(2) {
            run(list)
            compose.onNodeWithTag("route-lens-error").assertIsDisplayed()
        }
        compose.onNodeWithTag("route-lens-open-live").performClick()
        compose.onNodeWithTag("route-lens-live").assertIsDisplayed()
        list.assertDoesNotExist()
        compose.onNodeWithTag("route-lens-back").performClick()
        list.performScrollToKey("lens-transport")
        compose.onNodeWithTag("route-lens-port").assertTextContains("65536").performTextReplacement("443")
        run(list)
        compose.onNodeWithTag("route-lens-error").assertDoesNotExist()
        compose.onNodeWithTag("route-lens-result", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun evenTheLastLiveActionFitsANarrowEnglishDialogWithLargeText() {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, 1.5f),
                LocalWeaveLanguage provides WeaveLanguage.ENGLISH,
            ) {
                WeaveTheme {
                    Column(Modifier.requiredWidth(220.dp).verticalScroll(rememberScrollState())) {
                        ConnectionTracePanel(emptyList(), RoutingMode.RULE, null) {}
                    }
                }
            }
        }
        for (label in listOf("Start recording", "Refresh records", "Clear records")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            val layout = layouts.single()
            assertFalse("$label overflows at ${layout.size}, width=${layout.didOverflowWidth}, height=${layout.didOverflowHeight}",
                layout.hasVisualOverflow)
        }
    }

    @Test fun liveObservationsNeverFlashTheDefaultOrARejectedSavedExit() {
        val route = AppRoute("test.app", "Reader", "R", RouteTarget(RouteKind.FIXED, "Saved"), 0)
        val app = InstalledApp(route.packageName, route.appName, "R", 0)
        val owners = mutableStateOf<Map<Int, ConnectionOwner?>?>(null)
        val retained = mutableStateOf<RetainedConfiguration?>(null)
        var selected: TraceSelection? = null
        compose.setContent {
            WeaveTheme {
                Column {
                    ConnectionTraceRows(
                        listOf(AppConnectionTrace.Entry(42, 6, 443, 21)),
                        owners.value, listOf(route), RoutingMode.RULE, RouteTarget(RouteKind.FIXED, "Default"), retained.value,
                    ) { selected = it }
                }
            }
        }
        compose.onNodeWithText("UID 42").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("TCP :443").assertIsDisplayed()
        compose.onNodeWithText("Default", substring = true).assertDoesNotExist()
        compose.runOnIdle {
            retained.value = RetainedConfiguration(RoutingMode.DIRECT, "Fixture")
            owners.value = mapOf(42 to ConnectionOwner(app, 20))
        }
        compose.onNodeWithText("新配置未生效 · 原配置 · 直连").assertIsDisplayed()
        compose.onNodeWithText("Saved", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Reader").assert(hasText("TCP :443")).performClick()
        compose.runOnIdle {
            assertTrue(selected?.app === app)
            assertTrue(selected?.entry == AppConnectionTrace.Entry(42, 6, 443, 21))
            retained.value = null
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("配置出口 · Saved").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("配置出口 · Saved", substring = true).assertIsDisplayed()
        compose.onNodeWithText("新配置未生效", substring = true).assertDoesNotExist()
    }

    @Test fun unconfiguredOwnerOpensSimulationButSharedOrReassignedIdsStayReadOnly() {
        val app = InstalledApp("test.reader", "Reader", "R", 0)
        val udp = AppConnectionTrace.Entry(42, 17, 5353, 21)
        var selected: TraceSelection? = null
        compose.setContent {
            WeaveTheme {
                Column {
                    ConnectionTraceRows(
                        listOf(udp, udp.copy(uid = 43), udp.copy(atMillis = 19)),
                        mapOf(42 to ConnectionOwner(app, 20), 43 to null),
                        emptyList(), RoutingMode.RULE, null, null,
                    ) { selected = it }
                }
            }
        }
        compose.onNodeWithText("UID 43").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("UID 42").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("Reader").assert(hasText("UDP :5353")).performClick()
        compose.runOnIdle { assertTrue(selected == TraceSelection(app, udp)) }
        compose.onNodeWithText("配置出口 · 尚未选择出口").assertIsDisplayed()
    }

    @Test fun englishExplanationTranslatesRuleAndPreservesCustomExitName() {
        val userLabel = "直连"
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                WeaveTheme {
                    RouteLensDialog(emptyList(), RoutingMode.RULE, RouteTarget(RouteKind.FIXED, userLabel),
                        NetworkPreferences(), emptyList(), onDismiss = {})
                }
            }
        }
        run(compose.onNodeWithTag("route-lens-content"))
        compose.onNodeWithTag("route-lens-rule", useUnmergedTree = true).assertTextEquals("Default exit")
        compose.onNodeWithTag("route-lens-exit", useUnmergedTree = true).assertTextEquals(userLabel)
    }
}
