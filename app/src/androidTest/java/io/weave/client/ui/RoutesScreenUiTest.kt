package io.weave.client.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.domain.AppRoute
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Renders the production Routes screen with local fixtures; never touches the VPN. */
class RoutesScreenUiTest {
    @get:Rule val compose = createComposeRule()

    private val routes = listOf(
        AppRoute("com.openai.chat", "ChatGPT", "GP", RouteTarget(RouteKind.FIXED, "🇯🇵 东京 03"), 0xFF2F4858),
        AppRoute("com.google.android.youtube", "YouTube", "YT", RouteTarget(RouteKind.AUTO, "自动选择"), 0xFF8B5B4E),
        AppRoute("org.telegram.messenger", "Telegram", "TG", RouteTarget(RouteKind.GROUP, "Streaming"), 0xFF4C6A61),
        AppRoute("com.tencent.mm", "微信", "微", RouteTarget(RouteKind.DIRECT, "直连"), 0xFF4C6A61),
        AppRoute("com.eg.android.AlipayGphone", "支付宝", "支", RouteTarget(RouteKind.DIRECT, "直连"), 0xFF2F4858),
        AppRoute("com.ss.android.ugc.aweme", "抖音", "抖", RouteTarget(RouteKind.BLOCK, "阻止"), 0xFF8B5B4E),
    )

    @Test fun draggingAcrossTheLargePresetCannotWriteAndItsIndicatorStillFits() {
        val changes = mutableListOf<Boolean>()
        val scale = mutableStateOf(1.5f)
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, scale.value),
                LocalWeaveLanguage provides WeaveLanguage.ENGLISH,
            ) {
                WeaveTheme {
                    Box(Modifier.requiredSize(320.dp, 568.dp)) {
                        RoutesScreen({ changes += it }, emptyList(), {}, {}, {}, PaddingValues(0.dp))
                    }
                }
            }
        }
        for (fontScale in listOf(1.5f, 2f)) {
            compose.runOnIdle { scale.value = fontScale }
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithTag("routes-preset-label", useUnmergedTree = true)
                .assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            assertFalse(layouts.single().hasVisualOverflow)
            val marker = compose.onNodeWithTag("routes-preset-indicator", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode()
            assertTrue(marker.boundsInRoot.width > 0f)
        }
        compose.onNodeWithTag("routes-preset").performTouchInput { swipeRight() }
        compose.runOnIdle { assertTrue(changes.isEmpty()) }
    }

    @Test fun globalModeStillOffersIntentionalEditsAndTheExitIsAnActionNotAnEmptyRadio() {
        var opened = 0
        var added = 0
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                WeaveTheme {
                    RoutesScreen(
                        onPreset = { error("not a mode selection") },
                        routes = emptyList(), onRouteClick = {}, onAdd = { added++ }, onRouteLens = {},
                        contentPadding = PaddingValues(0.dp), routingMode = RoutingMode.GLOBAL,
                        defaultTarget = RouteTarget(RouteKind.FIXED, "直连"), onDefaultTarget = { opened++ },
                    )
                }
            }
        }
        val list = compose.onNodeWithTag("routes-list")
        list.performScrollToKey("mode-notice")
        compose.onNodeWithTag("routes-edit-for-later").assertIsDisplayed()
        list.performScrollToKey("default-exit")
        val exit = compose.onNodeWithTag("routes-default-exit").assertTextContains("直连")
        assertFalse(exit.fetchSemanticsNode().config.contains(SemanticsProperties.Selected))
        exit.performClick()
        list.performScrollToKey("routes:direct")
        compose.onNodeWithTag("routes-group-direct").performClick()
        compose.runOnIdle { assertEquals(1, opened); assertEquals(1, added) }
    }

    @Test fun savedDefaultExitUsesThePickerHintWithoutChangingTheSelection() {
        val saved = RouteTarget(RouteKind.FIXED, "Tokyo-01", "provider", "second")
        val nodes = mutableStateOf(listOf(
            ProxyNode("second", "🇨🇦 Tokyo-01", "", "other", "test", null),
            ProxyNode("first", "🇯🇵 Tokyo-01", "", "provider", "test", null),
            ProxyNode("second", "🇺🇸 Tokyo-01", "", "provider", "test", null),
        ))
        var opened = 0
        compose.setContent {
            FixtureShell(WeaveLanguage.ENGLISH) {
                RoutesScreen({}, emptyList(), {}, {}, {}, PaddingValues(0.dp),
                    defaultTarget = saved, defaultExitNodes = nodes.value, onDefaultTarget = { opened++ })
            }
        }
        compose.onNodeWithTag("routes-list").performScrollToKey("default-exit")
        val row = compose.onNodeWithTag("routes-default-exit")
        row.assertTextContains("US · Tokyo-01")
        compose.runOnIdle { nodes.value = nodes.value.map { it.copy(name = "Tokyo-01") } }
        row.assertTextContains("#2 · Tokyo-01").performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(RouteTarget(RouteKind.FIXED, "Tokyo-01", "provider", "second"), saved)
            nodes.value = emptyList()
        }
        row.assertTextContains("Tokyo-01")
    }

    @Test fun groupsRoutesAndOffersTheWayBackFromGlobalMode() {
        val mode = mutableStateOf(RoutingMode.RULE)
        val presets = mutableListOf<Boolean>()
        val clicked = mutableListOf<String>()
        val root = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(root.getExternalFilesDir(null), "qa/routes").apply { mkdirs() }
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme {
                    Surface(Modifier.fillMaxSize().testTag("qa-viewport")) {
                        RoutesScreen(
                            onPreset = { presets += it },
                            routes = routes,
                            onRouteClick = { clicked += it },
                            onAdd = {},
                            onRouteLens = {},
                            contentPadding = PaddingValues(0.dp),
                            routingMode = mode.value,
                            domesticDirect = true,
                            onModeSelected = { mode.value = it },
                        )
                    }
                }
            }
        }
        fun capture(name: String) = File(output, "$name.png").outputStream().use {
            compose.onNodeWithTag("qa-viewport").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }

        compose.onNodeWithText("大陆直连 · 海外代理").assertIsDisplayed()
        compose.onNodeWithText("ChatGPT").assertIsDisplayed()
        // Direct and blocked apps are folded until asked for.
        assertEquals(0, compose.onAllNodesWithText("微信").fetchSemanticsNodes().size)
        capture("routes-rule")

        compose.onNodeWithTag("routes-list").performScrollToKey("routes:direct")
        compose.onNodeWithTag("routes-group-direct").performClick()
        compose.onNodeWithText("微信").assertIsDisplayed().performClick()
        assertEquals(listOf("com.tencent.mm"), clicked)
        capture("routes-direct-open")

        compose.onNodeWithTag("routes-list").performScrollToKey("header")
        compose.onNodeWithTag("routes-preset").performClick()
        compose.onNodeWithText("全部代理").performClick()
        assertEquals(listOf(false), presets)

        compose.runOnIdle { mode.value = RoutingMode.GLOBAL }
        compose.onNodeWithTag("routes-list").performScrollToKey("mode-notice")
        compose.onNodeWithText("全局模式下分流不生效").assertIsDisplayed()
        capture("routes-global")
        compose.onNodeWithTag("routes-back-to-rules").performClick()
        compose.runOnIdle { assertEquals(RoutingMode.RULE, mode.value) }
        compose.onNodeWithTag("routes-list").performScrollToKey("header")
        compose.onNodeWithContentDescription("添加规则").assertIsDisplayed()
    }

    @Test fun proxyRoutesUseViewportComposition() = assertViewport(RouteKind.AUTO, null)

    @Test fun directRoutesUseViewportCompositionAfterExpanding() = assertViewport(RouteKind.DIRECT, "direct")

    @Test fun blockedRoutesUseViewportCompositionAfterExpanding() = assertViewport(RouteKind.BLOCK, "block")

    @Test fun routeSearchKeyboardCanCloseWithoutChangingTheResult() {
        val rule = AppRoute("tools.work.chat", "Messages", "M", RouteTarget(RouteKind.DIRECT, "直连"), 0)
        compose.setContent { WeaveTheme {
            RoutesScreen({}, listOf(rule), {}, {}, {}, PaddingValues(0.dp))
        } }
        val search = compose.onNodeWithTag("routes-search")
        compose.onNodeWithTag("routes-list").performScrollToKey("route-search")
        search.performClick().assertIsFocused()
        search.performTextInput("Messages tools.work")
        search.performImeAction()
        search.assertIsNotFocused()
        compose.onNodeWithTag("routes-list").performScrollToKey(routeItemKey(rule.packageName))
        compose.onNodeWithText(rule.appName).assertIsDisplayed()
        captureUxJourney(compose.onNodeWithTag("routes-list"), "ux10-route-search.png")
    }

    @Test fun insertionAndReorderKeepPackageAnchorAndOpenGroup() {
        val original = rows(RouteKind.DIRECT)
        val current = mutableStateOf(original)
        val clicked = mutableListOf<String>()
        showViewport({ current.value }, { clicked += it })
        val list = compose.onNodeWithTag("routes-list")
        list.performScrollToKey("routes:direct")
        compose.onNodeWithTag("routes-group-direct").performSemanticsAction(SemanticsActions.Expand)
        val anchor = original[256]
        list.performScrollToKey(routeItemKey(anchor.packageName))
        val row = compose.onNodeWithText(anchor.appName).assertIsDisplayed()
        val top = row.fetchSemanticsNode().boundsInRoot.top
        val listTop = list.fetchSemanticsNode().boundsInRoot.top
        // The preceding row is drawn behind the compact title, but a physical tap on the
        // title must not activate it. A tap on the keyed row below must still work.
        list.performTouchInput {
            val band = WeaveUiTokens.compactTitleHeight.toPx()
            assertTrue("anchor under compact title", top - listTop >= band - 1f)
            click(Offset(center.x, top - listTop - band / 2f))
        }
        compose.runOnIdle { assertTrue(clicked.isEmpty()) }

        compose.runOnIdle {
            val inserted = original.first().copy(packageName = "fixture.inserted", appName = "Inserted")
            current.value = listOf(inserted, original[1], original[0]) + original.drop(2)
        }
        assertEquals("anchor moved", top, row.fetchSemanticsNode().boundsInRoot.top, 1f)
        row.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(anchor.packageName), clicked) }

        list.performScrollToKey("routes:direct")
        compose.onNodeWithTag("routes-group-direct").performSemanticsAction(SemanticsActions.Collapse)
        assertEquals(0, compose.onAllNodesWithText(original.first().appName).fetchSemanticsNodes().size)
    }

    private fun assertViewport(kind: RouteKind, foldedKey: String?) {
        val fixtures = rows(kind)
        val active = linkedSetOf<String>()
        val entered = linkedSetOf<String>()
        val clicked = mutableListOf<String>()
        showViewport({ fixtures }, { clicked += it }) { pkg, isActive ->
            if (isActive) {
                entered += pkg
                active += pkg
            } else active -= pkg
        }
        val list = compose.onNodeWithTag("routes-list")
        if (foldedKey != null) {
            list.performScrollToNode(hasTestTag("routes-group-$foldedKey"))
            compose.runOnIdle { assertTrue(entered.isEmpty()) }
            assertEquals(0, compose.onAllNodesWithText("Q").fetchSemanticsNodes().size)
            compose.onNodeWithTag("routes-group-$foldedKey").performSemanticsAction(SemanticsActions.Expand)
        }

        val first = fixtures.first()
        val last = fixtures.last()
        for (step in 0 until 12) {
            val displayed = runCatching { compose.onNodeWithText(first.appName).assertIsDisplayed() }.isSuccess
            if (displayed) break
            list.performTouchInput { swipeUp(startY = center.y + 32f, endY = center.y - 32f, durationMillis = 400) }
        }
        compose.onNodeWithText(first.appName).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(first.packageName in active)
            assertFalse(last.packageName in entered)
            assertTrue("Composed ${entered.size} route rows before touching the tail", entered.size < 64)
        }
        list.performScrollToKey(routeItemKey(last.packageName))
        compose.onNodeWithText(last.appName).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(last.packageName in entered)
            assertEquals(listOf(last.packageName), clicked)
        }
    }

    @Test fun tappingAThreadNarrowsSearchWithoutChangingThePolicyOrExpansionState() {
        val clicks = mutableListOf<String>()
        val catalog = mutableStateOf(routes)
        showViewport(routeRows = { catalog.value }, onClick = { clicks += it })
        val list = compose.onNodeWithTag("routes-list")
        val direct = compose.onNodeWithTag("routes-count-direct")
        direct.performClick().assertIsSelected()
        list.performScrollToKey(routeItemKey("com.tencent.mm"))
        compose.onNodeWithText("微信").assertIsDisplayed()
        fun hasRule(pkg: String): Boolean =
            list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](routeItemKey(pkg)) >= 0
        assertFalse(hasRule("com.openai.chat"))
        list.performScrollToKey("route-search")
        val search = compose.onNodeWithTag("routes-search")
        search.performTextInput("com.openai")
        search.performImeAction()
        assertFalse(hasRule("com.openai.chat"))
        list.performScrollToKey("counts")
        direct.assertIsSelected().performClick()
        assertTrue(hasRule("com.openai.chat"))
        compose.onNodeWithTag("routes-search-clear").performClick()
        assertFalse(hasRule("com.tencent.mm"))
        direct.performClick()
        compose.runOnIdle { catalog.value = routes.filterNot { it.target.kind == RouteKind.DIRECT } }
        assertTrue(hasRule("com.openai.chat"))
        compose.runOnIdle { assertTrue(clicks.isEmpty()) }
    }

    @Test fun searchFindsAppsInsideFoldedGroupsByPackage() {
        showViewport(routeRows = { routes }, onClick = {})
        val list = compose.onNodeWithTag("routes-list")
        list.performScrollToKey("route-search")
        compose.onNodeWithTag("routes-search").performTextInput("COM.TENCENT")
        list.performScrollToKey(routeItemKey("com.tencent.mm"))
        compose.onNodeWithText("微信").assertIsDisplayed()
        compose.onNodeWithText("支付宝").assertDoesNotExist()
    }

    @Test fun supersededLargeRouteSearchDropsOldLazyKeysAndKeepsTheSearchFieldUsable() {
        fun route(id: String, label: String, kind: RouteKind) =
            AppRoute("search.$id", label, "R", RouteTarget(kind, "Fixture exit"), 0xFF2F4858)
        val old = route("old", "Previously visible", RouteKind.AUTO)
        val superseded = route("middle", "Abandoned result", RouteKind.AUTO)
        val picked = route("new-1", "Latest direct one", RouteKind.DIRECT)
        val latest = listOf(picked, route("new-2", "Latest direct two", RouteKind.DIRECT),
            route("new-3", "Latest blocked", RouteKind.BLOCK))
        val catalog = rows(RouteKind.DIRECT) + listOf(old, superseded) + latest
        val clicked = mutableListOf<String>()
        showViewport(routeRows = { catalog }, onClick = { clicked += it })
        val list = compose.onNodeWithTag("routes-list")
        val search = compose.onNodeWithTag("routes-search")
        fun index(route: AppRoute) =
            list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](routeItemKey(route.packageName))

        // Use the same editable-text action as input, without opening an IME in the fixture.
        fun type(value: String) {
            search.performSemanticsAction(SemanticsActions.SetText) { assertTrue(it(AnnotatedString(value))) }
        }

        list.performScrollToKey("route-search")
        type("Previously")
        compose.waitUntil(timeoutMillis = 5_000) { index(old) >= 0 }
        list.performScrollToKey("route-search")

        // Two separate committed input states, but no virtual-clock time for the 90 ms debounce.
        compose.mainClock.autoAdvance = false
        try {
            type("Abandoned")
            compose.mainClock.advanceTimeBy(32)
            search.assertIsDisplayed()
            assertEquals(-1, index(old))
            type("Latest")
            compose.mainClock.advanceTimeBy(32)
            search.assertIsDisplayed()
            assertEquals(-1, index(superseded))
        } finally {
            compose.mainClock.autoAdvance = true
        }

        compose.waitUntil(timeoutMillis = 5_000) { latest.all { index(it) >= 0 } }
        assertEquals(-1, index(old))
        assertEquals(-1, index(superseded))
        list.performScrollToKey("counts")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithTag("routes-filter-counts").assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.route_filter_counts, latest.size, catalog.size))
        listOf("0", "2", "1").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        list.performScrollToKey(routeItemKey(picked.packageName))
        compose.onNodeWithText(picked.appName).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(picked.packageName), clicked) }
    }

    private fun rows(kind: RouteKind): List<AppRoute> = List(512) { index ->
        AppRoute(
            "fixture.$index",
            "Fixture app ${index.toString().padStart(3, '0')}",
            "Q",
            RouteTarget(kind, "Fixture target"),
            0xFF2F4858,
        )
    }

    private fun showViewport(
        routeRows: () -> List<AppRoute>,
        onClick: (String) -> Unit,
        observer: ((String, Boolean) -> Unit)? = null,
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE,
                LocalRouteRowCompositionObserver provides observer,
            ) {
                WeaveTheme {
                    Box(Modifier.requiredSize(360.dp, 560.dp)) {
                        RoutesScreen(
                            onPreset = {},
                            routes = routeRows(),
                            onRouteClick = onClick,
                            onAdd = {},
                            onRouteLens = {},
                            contentPadding = PaddingValues(0.dp),
                        )
                    }
                }
            }
        }
    }
}
