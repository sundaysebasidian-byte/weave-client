package io.weave.client.ui

import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsSelected
import android.content.res.Configuration
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.test.platform.app.InstrumentationRegistry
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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.weave.client.WeaveLocales
import io.weave.client.domain.DashboardState
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.RoutingMode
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
        restore.emulateSavedInstanceStateRestore()
        assertTrue(list.fetchSemanticsNode().boundsInRoot.height > 0f)
        list.performScrollToNode(hasText("JP · Tokyo-01"))
        compose.onNodeWithText("JP · Tokyo-01").assertIsSelected()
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
        compose.onNodeWithTag("exit-picker-search-toggle").performClick()
        val list = compose.onNodeWithTag("exit-picker-list")
        val field = compose.onNode(hasSetTextAction())
        field.assertIsFocused()
        val usLabel = "US · Tokyo-01"
        field.performTextReplacement("us · tokyo-01")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("JP · Tokyo-01").fetchSemanticsNodes().isEmpty() }
        val resultIndex = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        assertTrue(resultIndex("node.us") >= 0)
        assertEquals(-1, resultIndex("node.jp"))
        // While searching, the page holds only matches.
        compose.onNodeWithText("自动选择").assertDoesNotExist()
        field.performImeAction()
        compose.onNodeWithText(usLabel).assertIsDisplayed()
        compose.onNodeWithTag("exit-picker-search-toggle").performClick()
        compose.onNodeWithText("自动选择").assertIsDisplayed()
        // The starred node leads the list, above every region.
        val placed = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        assertTrue(placed("node.us") < placed("node.jp"))
        list.performScrollToNode(hasText(usLabel))
        compose.onNodeWithText(usLabel).performClick()
        compose.runOnIdle {
            assertEquals(RouteTarget(RouteKind.FIXED, "Tokyo-01", provider.id, "us"), chosen.single())
        }
    }

    @Test fun deepExitListKeepsTheSearchInReachAndOpensAtTheChosenNode() {
        val provider = Subscription("fixture", "Transit", 180)
        val nodes = List(180) { ProxyNode("n$it", "Station $it", "", provider.id, "HTTP", null) }
        val chosen = mutableListOf<RouteTarget>()
        compose.setContent {
            FixtureShell {
                DefaultRouteTargetDialog(emptySet(), {}, {},
                    RouteTarget(RouteKind.FIXED, "Station 120", provider.id, "n120"), listOf(provider), nodes,
                    SubscriptionHealthState(), false, {}, {}, { chosen.add(it) })
            }
        }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Station 120").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithText("Station 120").assertIsSelected()
        // The search button is in the title bar, so no scrolling back is needed.
        compose.onNodeWithTag("exit-picker-search-toggle").assertIsDisplayed().performClick()
        val field = compose.onNode(hasSetTextAction())
        field.assertIsDisplayed().assertIsFocused().performTextReplacement("station 179")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Station 120").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Station 179").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("n179", chosen.single().nodeId) }
    }


    @Test fun primaryActionAccessibilityTracksConnectedStateOnOneActionNode() {
        val state = mutableStateOf(DashboardState(
            coreAvailable = true, hasUsableSubscription = true, routingMode = RoutingMode.DIRECT,
        ))
        var toggles = 0
        compose.setContent {
            FixtureShell(WeaveLanguage.ENGLISH) {
                HomeScreen({}, state.value, onConnect = { toggles++ }, onModeSelected = {},
                    onDefaultRouteClick = {}, onMoreClick = {}, onIpQuality = {}, contentPadding = PaddingValues(0.dp))
            }
        }
        // Compose semantics tests omit the fake Android accessibility descendants.
        // Read the real Android accessibility tree, with the previous state queried before each transition.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val owner = instrumentation.targetContext.packageName
        val labels = setOf(en("连接"), en("正在连接"), en("断开"))
        val click = AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK.id

        fun awaitAction(source: String, enabled: Boolean): AccessibilityNodeInfo {
            val label = en(source)
            val semantics = compose.onNodeWithTag("home-primary-action").assertIsDisplayed()
            val node = semantics.fetchSemanticsNode()
            val bounds = node.boundsInRoot
            val view = (node.root as ViewRootForTest).view
            val center = compose.runOnIdle {
                val origin = IntArray(2).also(view::getLocationOnScreen)
                (origin[0] + bounds.center.x.toInt()) to (origin[1] + bounds.center.y.toInt())
            }
            var found: AccessibilityNodeInfo? = null
            compose.waitUntil(10_000) {
                val root = automation.rootInActiveWindow ?: return@waitUntil false
                val pending = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
                val actions = mutableListOf<AccessibilityNodeInfo>()
                var visited = 0
                while (pending.isNotEmpty() && visited++ < 1000) {
                    val candidate = pending.removeFirst()
                    val area = Rect().also(candidate::getBoundsInScreen)
                    if (candidate.packageName?.toString() == owner && candidate.isVisibleToUser &&
                        area.contains(center.first, center.second) && candidate.contentDescription?.toString() in labels
                    ) actions.add(candidate)
                    for (i in 0 until candidate.childCount) candidate.getChild(i)?.let(pending::addLast)
                }
                val action = actions.singleOrNull()
                val onClick = action?.actionList?.singleOrNull { it.id == click }
                if (pending.isEmpty() && action != null && action.contentDescription?.toString() == label &&
                    action.className?.toString() == "android.widget.Button" && action.childCount == 0 &&
                    action.isEnabled == enabled &&
                    if (enabled) action.isClickable && onClick?.label?.toString() == label else onClick == null
                ) {
                    found = action
                    true
                } else false
            }
            return checkNotNull(found) { "Expected a single Android action node for $label" }
        }

        awaitAction("连接", enabled = true)
        compose.runOnIdle {
            state.value = state.value.copy(connectionState = ConnectionState.CONNECTING,
                networkPathStatus = NetworkPathStatus.STARTING)
        }
        awaitAction("正在连接", enabled = false)
        compose.runOnIdle {
            state.value = state.value.copy(connectionState = ConnectionState.CONNECTED,
                networkPathStatus = NetworkPathStatus.TUN_READY)
        }
        assertTrue(awaitAction("断开", enabled = true).performAction(click))
        compose.runOnIdle {
            assertEquals(1, toggles)
            state.value = state.value.copy(connectionState = ConnectionState.DISCONNECTED,
                networkPathStatus = NetworkPathStatus.INACTIVE)
        }
        awaitAction("连接", enabled = true)
    }

    @Test fun holdingANodeStarsItWithoutChoosingIt() {
        val provider = Subscription("fixture", "Transit", 2)
        val nodes = List(2) { ProxyNode("n$it", "Station $it", "", provider.id, "HTTP", null) }
        val starred = mutableListOf<String>()
        val chosen = mutableListOf<RouteTarget>()
        compose.setContent {
            FixtureShell {
                DefaultRouteTargetDialog(emptySet(), { starred.add(it.id) }, {}, null, listOf(provider), nodes,
                    SubscriptionHealthState(), false, {}, {}, { chosen.add(it) })
            }
        }
        compose.onNodeWithText("Station 1").performTouchInput { longClick() }
        compose.runOnIdle {
            assertEquals(listOf("n1"), starred)
            assertTrue(chosen.isEmpty())
        }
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

    @Test fun selectedFixedExitRemainsDistinguishableInTheCapsule() {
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
        }
        checkLabel("US · Tokyo-01")
        compose.runOnIdle { nodes.value = nodes.value.map { it.copy(name = "Tokyo-01") } }
        checkLabel("#2 · Tokyo-01")
    }

    @Test fun missingExitReadsWholeAndImportedNodeIsNotTranslated() {
        val state = mutableStateOf(DashboardState(coreAvailable = true, hasUsableSubscription = false))
        compose.setContent {
            FixtureShell(WeaveLanguage.ENGLISH, 2f) {
                Box(Modifier.requiredWidth(320.dp)) {
                    HomeScreen({}, state.value, onConnect = {}, onModeSelected = {}, onDefaultRouteClick = {},
                        onMoreClick = {}, onIpQuality = {}, contentPadding = PaddingValues(0.dp))
                }
            }
        }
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
        // With a subscription the app picks by itself, so nothing is missing.
        compose.runOnIdle { state.value = state.value.copy(hasUsableSubscription = true) }
        compose.onNodeWithTag("home-exit-choice").assertTextContains(en("自动选择"))
        compose.runOnIdle {
            state.value = state.value.copy(defaultRouteTarget = RouteTarget(RouteKind.FIXED, "直连", "provider", "node"))
        }
        compose.onNodeWithTag("home-exit-choice").assertTextContains("直连")
    }
}
