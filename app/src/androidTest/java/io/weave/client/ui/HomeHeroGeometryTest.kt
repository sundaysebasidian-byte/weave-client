package io.weave.client.ui

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.RetainedConfiguration
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.WeaveLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Layout checks for the Home connection hero, driven by the debug fixtures. Everything is local:
 * no VPN, permission or network. The headline guarantee is that the hero's outer size does not
 * depend on the connection state.
 */
class HomeHeroGeometryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun brokenAndOfflineLinesOfferDifferentActionsAndRecover() {
        val initial = HomeFixtures.byName("connected-unverified").state
        val state = mutableStateOf(initial.copy(exitSignal = io.weave.client.core.control.ExitSignal.SILENT))
        var switches = 0
        var settings = 0
        compose.setContent {
            FixtureShell {
                HomeScreen(onScrolling = {}, state = state.value, onConnect = {}, onModeSelected = {},
                    onDefaultRouteClick = { switches++ }, onNetworkSettings = { settings++ },
                    onMoreClick = {}, onIpQuality = {}, contentPadding = PaddingValues(0.dp),
                    onCheckLink = { error("Repair actions must not probe") })
            }
        }
        val line = compose.onNodeWithTag("home-link")
        line.assertContentDescriptionEquals("节点不通").performClick()
        compose.runOnIdle { state.value = state.value.copy(networkPathStatus = NetworkPathStatus.WAITING_NETWORK) }
        line.assertContentDescriptionEquals("本地没网").performClick()
        compose.runOnIdle {
            assertEquals(1, switches)
            assertEquals(1, settings)
            state.value = initial
        }
        line.assertContentDescriptionEquals("连通性未检测")
    }

    private data class Config(val widthDp: Int, val fontScale: Float, val language: WeaveLanguage)

    private val configs = listOf(320, 360, 411).flatMap { width ->
        listOf(1f, 1.3f, 2f).flatMap { scale ->
            WeaveLanguage.entries.map { language -> Config(width, scale, language) }
        }
    }

    private fun label(source: String) = localizeWeaveText(source, WeaveLanguage.ENGLISH)

    @Test
    fun heroOuterSizeIsIdenticalInEveryState() {
        val index = mutableStateOf(0)
        val config = mutableStateOf(configs.first())
        compose.setContent {
            val current = config.value
            Box(Modifier.requiredWidth(current.widthDp.dp).fillMaxHeight()) {
                HomeFixtureContent(
                    case = HomeFixtures.cases[index.value],
                    language = current.language,
                    fontScale = current.fontScale,
                )
            }
        }
        configs.forEach { current ->
            compose.runOnIdle { config.value = current }
            val sizes = HomeFixtures.cases.indices.map { position ->
                compose.runOnIdle { index.value = position }
                compose.waitForIdle()
                compose.onNodeWithTag("home-hero").fetchSemanticsNode().size
            }
            assertEquals(
                "hero size must not depend on state at $current: " +
                    HomeFixtures.cases.map { it.name }.zip(sizes).joinToString { (name, size) -> "$name=$size" },
                1,
                sizes.toSet().size,
            )
        }
    }

    @Test
    fun heroSizeFollowsFontScaleNotState() {
        val scale = mutableStateOf(1f)
        compose.setContent {
            Box(Modifier.requiredWidth(360.dp).fillMaxHeight()) {
                HomeFixtureContent(case = HomeFixtures.byName("connected-verified"), fontScale = scale.value)
            }
        }
        val heights = listOf(1f, 1.3f, 2f).map { value ->
            compose.runOnIdle { scale.value = value }
            compose.waitForIdle()
            compose.onNodeWithTag("home-hero").fetchSemanticsNode().size.height
        }
        assertTrue("a larger font must give the hero more room: $heights", heights[0] < heights[1] && heights[1] < heights[2])
    }

    @Test
    fun modeControlHasNoCaptionAndKeepsItsThreeLabels() {
        val mode = mutableStateOf(RoutingMode.RULE)
        compose.setContent {
            val base = HomeFixtures.byName("disconnected-ready")
            HomeFixtureContent(
                case = HomeFixtures.Case(base.name, base.state.copy(routingMode = mode.value)),
                language = WeaveLanguage.ENGLISH,
            )
        }
        // The capsule shows the selected mode; the dial it opens carries all three.
        compose.onNodeWithTag("home-mode-chip").performClick()
        RoutingMode.entries.forEach { selected ->
            compose.runOnIdle { mode.value = selected }
            compose.waitForIdle()
            RoutingMode.entries.forEach { entry ->
                compose.onNode(
                    hasText(label(entry.label)) and hasAnyAncestor(hasTestTag("home-mode-selector")),
                ).assertIsDisplayed()
            }
            listOf(
                "应用与域名规则优先，其余流量走默认出口",
                "应用分流暂停，流量统一走默认出口",
                "全局直连已选择，代理不会接管流量",
            ).forEach { caption -> compose.onNodeWithTextAbsent(label(caption)) }
        }
    }

    @Test
    fun connectedHeroCarriesOneStatusAndNoTunnelPillOrDisclaimerParagraph() {
        compose.setContent {
            HomeFixtureContent(HomeFixtures.byName("connected-unverified"), WeaveLanguage.ENGLISH)
        }
        compose.onNodeWithText(label("已连接")).assertIsDisplayed()
        compose.onNodeWithTextAbsent(label("连通性未检测"))
        compose.onNodeWithContentDescription(label("断开")).assertIsDisplayed()
        // The old hero repeated the state as a pill and explained itself in a sentence.
        compose.onNodeWithTextAbsent(label("隧道已建立"))
        compose.onNodeWithTextAbsent(label("连接状态"))
        compose.onNodeWithTextAbsent(label("内核已安装"))
        compose.onNodeWithTextAbsent(label("隧道状态不等于出口可达；可在网络与隐私检测中验证。"))
        // The retired jargon, and no verified claim for a tunnel that is only up.
        compose.onNodeWithTextAbsent(label("出口待验证"))
        compose.onNodeWithTextAbsent(label("出口已验证"))
    }

    @Test
    fun anOrdinaryConnectionLeavesItsStateToTheLine() {
        val case = mutableStateOf(HomeFixtures.byName("connected-unverified"))
        val check = mutableStateOf<LinkCheck?>(null)
        var checks = 0
        compose.setContent {
            FixtureShell {
                HomeScreen(
                    onScrolling = {}, state = case.value.state, onConnect = {}, onModeSelected = {}, onDefaultRouteClick = {},
                    onMoreClick = {}, onIpQuality = {}, contentPadding = PaddingValues(0.dp),
                    linkCheck = check.value, onCheckLink = { checks++ },
                )
            }
        }
        val link = compose.onNodeWithTag("home-link")
        compose.onNodeWithTextAbsent("连通性未检测")
        link.assertContentDescriptionEquals("连通性未检测").performClick()
        compose.runOnIdle { assertEquals(1, checks); check.value = LinkCheck(running = true) }
        // A second tap while the first is on its way does nothing.
        link.assertIsNotEnabled()
        compose.runOnIdle { check.value = LinkCheck(running = false, latencyMs = null) }
        link.assertContentDescriptionEquals("节点不通")
        compose.onNodeWithText("请检查出口或网络").assertIsDisplayed()
        compose.runOnIdle {
            check.value = null
            case.value = HomeFixtures.byName("connected-verified")
        }
        link.assertContentDescriptionEquals("出口已验证")
        compose.onNodeWithTextAbsent("出口已验证")
        // A tunnel that is waiting or recovering says so in words.
        listOf("connected-recovering", "connected-waiting-network").forEach { name ->
            compose.runOnIdle { case.value = HomeFixtures.byName(name) }
            compose.waitForIdle()
            compose.onNodeWithTagAbsent("home-hero-glyph-check")
        }
    }

    @Test
    fun statusBlockKeepsItsFrameAtDefaultScale() {
        var density = 1f
        compose.setContent {
            density = androidx.compose.ui.platform.LocalDensity.current.density
            Box(Modifier.requiredWidth(360.dp).fillMaxHeight()) {
                HomeFixtureContent(HomeFixtures.byName("connected-unverified"))
            }
        }
        compose.waitForIdle()
        val heightDp = compose.onNodeWithTag("home-hero").fetchSemanticsNode().size.height / density
        // Eyebrow, one serif display line and one exit line measured 133dp on API 36. The band flags
        // a headline that starts wrapping or a slot that stops reserving its largest variant.
        assertTrue("status block is ${heightDp}dp tall", heightDp in 126f..140f)
    }

    @Test
    fun heroActionsKeepTheirCallbacksAndEnabledState() {
        var connects = 0
        var exitChoices = 0
        val case = mutableStateOf(HomeFixtures.byName("connected-unverified"))
        compose.setContent {
            FixtureShell {
                HomeScreen(
                    onScrolling = {},
                    state = case.value.state,
                    onConnect = { connects++ },
                    onModeSelected = {},
                    onDefaultRouteClick = { exitChoices++ },
                    onMoreClick = {},
                    onIpQuality = {},
                    contentPadding = PaddingValues(0.dp),
                )
            }
        }
        // While connecting, the headline and the action share a label; only the action clicks.
        fun heroAction(source: String) =
            compose.onNode(hasContentDescription(source) and hasClickAction() and hasAnyAncestor(hasTestTag("home-capsule")))
        fun show(name: String) {
            compose.runOnIdle { case.value = HomeFixtures.byName(name) }
            compose.waitForIdle()
        }

        heroAction("断开").assertIsEnabled().performClick()
        assertEquals(1, connects)
        show("error-no-message")
        heroAction("重试连接").assertIsEnabled().performClick()
        assertEquals(2, connects)
        // A deleted exit leads with choosing a new one; it must not start a connection.
        show("disconnected-invalid-exit")
        heroAction("选择出口").assertIsEnabled().performClick()
        assertEquals(1, exitChoices)
        assertEquals(2, connects)
        show("disconnected-ready")
        heroAction("连接").assertIsEnabled().performClick()
        assertEquals(3, connects)
        // Connecting cannot be submitted twice, and a missing core cannot connect at all.
        show("connecting")
        heroAction("正在连接").assertIsNotEnabled()
        show("disconnected-core-missing")
        heroAction("连接").assertIsNotEnabled()
        assertEquals(3, connects)
        compose.runOnIdle {
            val connecting = HomeFixtures.byName("connecting").state
            case.value = HomeFixtures.Case("waiting", connecting.copy(networkPathStatus = NetworkPathStatus.WAITING_NETWORK))
        }
        heroAction("断开").assertIsEnabled().performClick()
        assertEquals(4, connects)
    }

    @Test
    fun narrowHomeFeedbackLeavesBothControlsTouchableAtLargeFont() {
        val notice = "Fixture: a separate operation is pending"
        val host = androidx.compose.material3.SnackbarHostState()
        val state = mutableStateOf(HomeFixtures.byName("connecting").state)
        var taps = 0
        var picks = 0
        compose.setContent {
            Box(Modifier.requiredWidth(320.dp).fillMaxHeight()) {
                FixtureShell(fontScale = 1.6f) {
                    HomeScreen(
                        onScrolling = {}, state = state.value, onConnect = { taps++ },
                        onModeSelected = {}, onDefaultRouteClick = { picks++ }, onMoreClick = {},
                        onIpQuality = {}, contentPadding = PaddingValues(0.dp), snackbar = host,
                    )
                    androidx.compose.runtime.LaunchedEffect(host) {
                        host.showSnackbar(notice, duration = androidx.compose.material3.SnackbarDuration.Indefinite)
                    }
                }
            }
        }
        val capsule = compose.onNodeWithTag("home-capsule")
        val primary = compose.onNodeWithTag("home-primary-action")
        val picker = compose.onNodeWithTag("home-exit-choice")
        val message = compose.onNodeWithText(notice)
        fun checkClear() {
            message.assertIsDisplayed()
            assertTrue("feedback must end above the stacked capsule",
                message.fetchSemanticsNode().boundsInRoot.bottom <= capsule.fetchSemanticsNode().boundsInRoot.top)
            picker.performTouchInput { click(center) }
        }
        checkClear()
        primary.assertIsNotEnabled()
        for (fixture in listOf("connected-unverified", "error-with-message")) {
            compose.runOnIdle { state.value = HomeFixtures.byName(fixture).state }
            checkClear()
            primary.assertIsEnabled().performTouchInput { click(center) }
        }
        compose.runOnIdle {
            assertEquals(3, picks)
            assertEquals(2, taps)
            host.currentSnackbarData?.dismiss()
        }
        compose.onNodeWithText("Fixture: configuration rejected").assertExists()
    }

    @Test
    fun rejectedModeSeparatesTheRunningSummaryFromTheSavedChoice() {
        val saved = HomeFixtures.byName("connected-unverified").state.copy(routingMode = RoutingMode.GLOBAL)
        val retained = RetainedConfiguration(RoutingMode.DIRECT, "Fixture failure")
        val state = mutableStateOf(saved.copy(retainedConfiguration = retained))
        compose.setContent {
            HomeFixtureContent(HomeFixtures.Case("retained", state.value), WeaveLanguage.ENGLISH)
        }
        compose.onNodeWithText("${label("直连")} · ${label("原配置")}").assertIsDisplayed()
        compose.onNodeWithText(label("新配置未生效")).assertIsDisplayed()
        compose.onNodeWithText(retained.reason).assertIsDisplayed()
        compose.onNode(hasText(label("全局")) and hasAnyAncestor(hasTestTag("home-capsule"))).assertIsDisplayed()
        compose.onNodeWithContentDescription(label("断开")).assertIsEnabled()
        compose.runOnIdle { state.value = saved }
        compose.onNodeWithTextAbsent(retained.reason)
        compose.onNodeWithTextAbsent(label("新配置未生效"))
    }

    @Test
    fun failureGuidanceIsASeparateSurfaceBelowTheHero() {
        compose.setContent {
            HomeFixtureContent(HomeFixtures.byName("error-with-message"), WeaveLanguage.ENGLISH)
        }
        val hero = compose.onNodeWithTag("home-hero").fetchSemanticsNode().boundsInRoot
        val reason = compose.onNodeWithText("Fixture: configuration rejected").fetchSemanticsNode().boundsInRoot
        val change = compose.onNodeWithText(label("更换出口")).fetchSemanticsNode().boundsInRoot
        assertTrue("the reason must not sit inside the hero frame", reason.top >= hero.bottom)
        assertTrue("the exit change belongs to the same surface as the reason", change.top >= hero.bottom)
        // Retry stays in the connection capsule, as the single primary action.
        compose.onNode(hasContentDescription(label("重试连接")) and hasAnyAncestor(hasTestTag("home-capsule")))
            .assertIsDisplayed()
    }

    /** Screenshots of every fixture plus the hero's bounds, for the CG handoff. Not an assertion. */
    @Test
    fun exportStateGallery() {
        val index = mutableStateOf(0)
        compose.setContent { HomeFixtureContent(HomeFixtures.cases[index.value], WeaveLanguage.SIMPLIFIED_CHINESE) }
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(app.getExternalFilesDir(null), "qa/states").apply { mkdirs() }
        val bounds = HomeFixtures.cases.mapIndexed { position, case ->
            compose.runOnIdle { index.value = position }
            compose.waitForIdle()
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val hero = compose.onNodeWithTag("home-hero").fetchSemanticsNode().boundsInRoot
            File(folder, "home-${case.name}.png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            """{"name":"${case.name}","rootWidthPx":${root.width.toInt()},"rootHeightPx":${root.height.toInt()},""" +
                """"heroLeftPx":${hero.left.toInt()},"heroTopPx":${hero.top.toInt()},""" +
                """"heroWidthPx":${hero.width.toInt()},"heroHeightPx":${hero.height.toInt()}}"""
        }
        File(folder, "home-hero-bounds.json").writeText(bounds.joinToString(prefix = "[\n  ", separator = ",\n  ", postfix = "\n]\n"))
    }
}

/** `onNodeWithText(...).assertDoesNotExist()` without importing it at every call site. */
private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onNodeWithTextAbsent(text: String) {
    onNode(hasText(text)).assertDoesNotExist()
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onNodeWithTagAbsent(tag: String) {
    onNode(hasTestTag(tag)).assertDoesNotExist()
}
