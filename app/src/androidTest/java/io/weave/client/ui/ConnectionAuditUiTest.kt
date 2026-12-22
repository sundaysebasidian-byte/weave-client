package io.weave.client.ui

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.weave.client.WeaveLocales
import io.weave.client.domain.DashboardState
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.Subscription
import io.weave.client.domain.WeaveLanguage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic data only. Device/window matrix runs should also cover actual 568×320 and 800×360. */
class ConnectionAuditUiTest {
    @get:Rule val compose = createComposeRule()

    @Composable private fun shortWindow(content: @Composable () -> Unit) {
        FixtureShell(language = WeaveLanguage.ENGLISH, fontScale = 2f) {
            val config = Configuration(LocalConfiguration.current).apply { screenHeightDp = 320 }
            CompositionLocalProvider(LocalConfiguration provides config, content = content)
        }
    }

    private fun en(source: String) = localizeWeaveText(source, WeaveLanguage.ENGLISH)

    @Test fun paintedTitleRejectsTouchButVisibleRowStillWorks() {
        var clicks = 0
        var insetPx = 0
        compose.setContent {
            FixtureShell {
                insetPx = WindowInsets.statusBars.getTop(LocalDensity.current)
                val state = rememberLazyListState(initialFirstVisibleItemIndex = 1)
                LazyColumn(Modifier.fillMaxSize().weaveCompactTitle("分流", state).testTag("list"), state = state) {
                    items(10) { Box(Modifier.fillMaxWidth().height(160.dp).clickable { clicks++ }) }
                }
            }
        }
        val list = compose.onNodeWithTag("list")
        list.performTouchInput { click(Offset(centerX, insetPx + 25.dp.toPx())) }
        compose.runOnIdle { assertEquals(0, clicks) }
        list.performTouchInput { click(Offset(centerX, insetPx + 80.dp.toPx())) }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun compactDisclosureScrollsFromHeadingThroughLastPointToBothDecisions() {
        var confirmed = 0
        var cancelled = 0
        compose.setContent {
            shortWindow {
                VpnDisclosureDialog(false, VpnDisclosureMode.CONNECT, { cancelled++ }, { confirmed++ })
            }
        }
        val body = compose.onNodeWithTag("vpn-disclosure-body")
        assertTrue(body.assert(hasScrollAction()).fetchSemanticsNode().boundsInRoot.height > 0f)
        for (source in listOf("VPN 数据路径说明", "服务边界", "第三方可见性")) {
            compose.onNodeWithText(en(source)).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText(en("暂不连接")).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, cancelled); assertEquals(0, confirmed) }
        compose.onNodeWithText(en("理解并继续")).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, confirmed) }
    }

    @Test fun longProviderDoesNotDisplaceFixedExitsAndRotationKeepsTheSelectionScreen() {
        val provider = Subscription("provider", "Fixture" + "A".repeat(51), 2)
        val nodes = listOf(
            ProxyNode("jp", "🇯🇵 Tokyo-01", "", provider.id, "test", null),
            ProxyNode("us", "🇺🇸 Tokyo-01", "", provider.id, "test", null),
        )
        val chosen = mutableListOf<RouteTarget>()
        val restore = StateRestorationTester(compose)
        restore.setContent {
            shortWindow {
                DefaultRouteTargetDialog(emptySet(), {}, {},
                    RouteTarget(RouteKind.FIXED, "Tokyo-01", provider.id, "jp"), listOf(provider), nodes,
                    SubscriptionHealthState(), false, {}, {}, { chosen.add(it) })
            }
        }
        val list = compose.onNodeWithTag("exit-picker-list")
        list.performScrollToNode(hasText(provider.name))
        compose.onNodeWithText(provider.name).performClick()
        compose.onNodeWithContentDescription(en("更换订阅")).assertIsDisplayed()
        restore.emulateSavedInstanceStateRestore()
        assertTrue(list.fetchSemanticsNode().boundsInRoot.height > 0f)
        compose.onNodeWithTag("picker-current-exit").assertTextContains("JP · Tokyo-01", substring = true)
        for (label in listOf("JP · Tokyo-01", "US · Tokyo-01")) {
            list.performScrollToNode(hasText(label))
            compose.onNodeWithText(label).assertIsDisplayed()
        }
        compose.onNodeWithText("US · Tokyo-01").performClick()
        compose.runOnIdle {
            assertEquals(RouteTarget(RouteKind.FIXED, "Tokyo-01", provider.id, "us"), chosen.single())
        }
    }

    @Test fun visibleExitLabelSearchSelectsTheRightProviderNode() {
        val provider = Subscription("fixture", "Transit", 2)
        val nodes = listOf(
            ProxyNode("jp", "🇯🇵 Tokyo-01", "", provider.id, "HTTP", null),
            ProxyNode("us", "🇺🇸 Tokyo-01", "", provider.id, "HTTP", null),
            ProxyNode("us", "US · Tokyo-01", "", "other", "HTTP", null),
        )
        val chosen = mutableListOf<RouteTarget>()
        compose.setContent {
            FixtureShell {
                DefaultRouteTargetDialog(setOf("fixture/us"), {}, {}, null, listOf(provider), nodes,
                    SubscriptionHealthState(), false, {}, {}, { chosen.add(it) })
            }
        }
        compose.onNodeWithText(provider.name).performClick()
        val list = compose.onNodeWithTag("exit-picker-list")
        val field = compose.onNode(hasSetTextAction())
        val usLabel = "US · Tokyo-01"
        fun assertQuery(expected: String) {
            field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(expected)))
        }
        fun search(query: String) {
            list.performScrollToNode(hasSetTextAction())
            field.performTextReplacement(query)
            assertQuery(query)
            val resultIndex = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
            assertTrue(resultIndex("node.us") >= 0)
            assertEquals(-1, resultIndex("node.jp"))
            // Finish the real IME Search action before measuring the scrollable result.
            field.performImeAction()
            list.performScrollToNode(hasText(usLabel))
            compose.onNodeWithText(usLabel).assertIsDisplayed()
        }
        search("us · tokyo-01")
        compose.onNodeWithText("JP · Tokyo-01").assertDoesNotExist()
        compose.onNodeWithText("自动选择").assertDoesNotExist()
        list.performScrollToNode(hasSetTextAction())
        compose.onNodeWithContentDescription("清除搜索").performClick()
        assertQuery("")
        list.performScrollToNode(hasText("只看收藏"))
        compose.onNodeWithText("只看收藏").performClick()
        search("US")
        compose.onNodeWithText(usLabel).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(RouteTarget(RouteKind.FIXED, "Tokyo-01", provider.id, "us"), chosen.single())
        }
    }

    @Test fun deepExitSearchReturnsToTheFieldWithoutLosingTheQuery() {
        val provider = Subscription("fixture", "Transit", 180)
        val nodes = List(180) { ProxyNode("n$it", "Station $it", "", provider.id, "HTTP", null) }
        val chosen = mutableListOf<RouteTarget>()
        compose.setContent {
            FixtureShell {
                DefaultRouteTargetDialog(emptySet(), {}, {}, null, listOf(provider), nodes,
                    SubscriptionHealthState(), false, {}, {}, { chosen.add(it) })
            }
        }
        compose.onNodeWithText(provider.name).performClick()
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement("Station")
        field.assertIsFocused().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Station")),
        )
        // Scroll the broad list without explicitly dismissing its keyboard.
        val action = compose.onNodeWithContentDescription("搜索节点或协议")
        action.assertDoesNotExist()
        compose.onNodeWithTag("exit-picker-list").performScrollToIndex(130)
        action.assertIsDisplayed().performClick()
        field.assertIsDisplayed().assertIsFocused().assertTextContains("Station")
        field.performTextReplacement("station 179")
        field.assertIsFocused().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("station 179")),
        )
        // A short dialog may require an actual scroll while the keyboard remains open.
        compose.onNodeWithTag("exit-picker-list").performScrollToNode(hasText("Station 179"))
        compose.onNodeWithText("Station 179").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("n179", chosen.single().nodeId) }
    }

    @Test fun emptyProviderListOffersDirectOnlyWhenThePolicyAllowsIt() {
        val proxyOnly = mutableStateOf(true)
        val choices = mutableListOf<RouteTarget>()
        compose.setContent {
            FixtureShell {
                RouteTargetDialog(emptySet(), {}, {}, "Fixture", "fixture", null, emptyList(), emptyList(),
                    SubscriptionHealthState(), false, {}, {}, { choices.add(it) }, null, proxyOnly.value)
            }
        }
        compose.onNodeWithText("直连").assertDoesNotExist()
        compose.runOnIdle { proxyOnly.value = false }
        compose.onNodeWithTag("exit-picker-list").performScrollToNode(hasText("直连"))
        compose.onNodeWithText("直连").performClick()
        compose.runOnIdle { assertEquals(RouteKind.DIRECT, choices.single().kind) }
    }

    private fun layout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(results)) }
        return results.single()
    }

    @Test fun narrowLargeTypeDockUsesWholeLabelsAndKeepsFullAccessibleNames() {
        val scale = mutableStateOf(1.5f)
        compose.setContent {
            FixtureShell(WeaveLanguage.ENGLISH, scale.value) {
                val english = WeaveLocales.wrap(LocalContext.current, WeaveLanguage.ENGLISH)
                CompositionLocalProvider(LocalResources provides english.resources) {
                    Box(Modifier.requiredWidth(320.dp)) {
                        WeaveNavigationDock(Destination.entries, Destination.HOME, 0, { 0f }, {}, {}, {})
                    }
                }
            }
        }
        for (size in listOf(1.5f, 2f)) {
            compose.runOnIdle { scale.value = size }
            for (tab in Destination.entries) {
                val parent = hasTestTag("navigation-tab-${tab.name}")
                val full = hasText(en(tab.label))
                compose.onNode(parent and full).assertIsDisplayed().assertHasClickAction()
                val result = layout(compose.onNode(full and hasAnyAncestor(parent), useUnmergedTree = true))
                assertEquals(1, result.lineCount)
                assertFalse("${tab.name} at $size", result.isLineEllipsized(0))
            }
        }
    }

    @Test fun capsuleStacksWhenTextNeedsRoomButReturnsToOneRowOnRegularPhones() {
        val narrow = mutableStateOf(true)
        val dashboard = DashboardState(coreAvailable = true, hasUsableSubscription = true)
        compose.setContent {
            FixtureShell(WeaveLanguage.ENGLISH, if (narrow.value) 1.5f else 1f) {
                Box(Modifier.requiredWidth(if (narrow.value) 320.dp else 360.dp)) {
                    ConnectionCapsule(dashboard, dashboard, {}, {}, {}, {}, Modifier.padding(horizontal = 16.dp))
                }
            }
        }
        fun exit() = compose.onNodeWithTag("home-exit-choice").fetchSemanticsNode().boundsInRoot
        fun button() = compose.onNodeWithTag("home-primary-action").fetchSemanticsNode().boundsInRoot
        assertTrue(exit().bottom <= button().top)
        compose.runOnIdle { narrow.value = false }
        assertTrue(exit().top < button().bottom && button().top < exit().bottom)
    }

    @Test fun selectedFixedExitRemainsDistinguishableInTheHeaderAndCapsule() {
        val selected = RouteTarget(RouteKind.FIXED, "Tokyo-01", "provider", "second")
        val nodes = mutableStateOf(listOf(
            ProxyNode("first", "🇯🇵 Tokyo-01", "", "provider", "test", null),
            ProxyNode("second", "🇺🇸 Tokyo-01", "", "provider", "test", null),
        ))
        compose.setContent {
            FixtureShell(WeaveLanguage.ENGLISH) {
                HomeScreen({}, DashboardState(defaultRouteTarget = selected), onConnect = {}, onModeSelected = {},
                    onDefaultRouteClick = {}, onMoreClick = {}, onIpQuality = {}, contentPadding = PaddingValues(0.dp),
                    nodes = nodes.value)
            }
        }
        fun checkLabel(text: String) {
            compose.onNodeWithTag("home-exit-choice").assertTextContains(text)
            compose.onNodeWithText("$text · ", substring = true).assertExists()
        }
        checkLabel("US · Tokyo-01")
        compose.runOnIdle { nodes.value = nodes.value.map { it.copy(name = "Tokyo-01") } }
        checkLabel("#2 · Tokyo-01")
    }

    @Test fun missingExitHintIsCompleteAndImportedNodeIsNotTranslated() {
        val state = mutableStateOf(DashboardState(coreAvailable = true, hasUsableSubscription = true))
        compose.setContent {
            FixtureShell(WeaveLanguage.ENGLISH, 2f) {
                Box(Modifier.requiredWidth(320.dp)) {
                    HomeScreen({}, state.value, onConnect = {}, onModeSelected = {}, onDefaultRouteClick = {},
                        onMoreClick = {}, onIpQuality = {}, contentPadding = PaddingValues(0.dp))
                }
            }
        }
        val hint = compose.onNodeWithTag("home-automatic-exit").performScrollTo().assertIsDisplayed()
        assertFalse(layout(hint).hasVisualOverflow)
        val chooser = compose.onNodeWithText(en("选择出口"), useUnmergedTree = true)
        val choice = layout(chooser.assertIsDisplayed())
        assertFalse(
            "Choose exit overflow: size=${choice.size}, bounds=${choice.layoutInput.constraints}, " +
                "lines=${choice.lineCount}, width=${choice.didOverflowWidth}, height=${choice.didOverflowHeight}",
            choice.hasVisualOverflow,
        )
        for (word in Regex("""\S+""").findAll(choice.layoutInput.text.text)) {
            assertEquals("Split action word: ${word.value}",
                choice.getLineForOffset(word.range.first), choice.getLineForOffset(word.range.last))
        }
        compose.runOnIdle {
            state.value = state.value.copy(defaultRouteTarget = RouteTarget(RouteKind.FIXED, "直连", "provider", "node"))
        }
        compose.onNodeWithTag("home-automatic-exit").assertDoesNotExist()
        compose.onNodeWithTag("home-exit-choice").assertTextContains("直连")
    }
}
