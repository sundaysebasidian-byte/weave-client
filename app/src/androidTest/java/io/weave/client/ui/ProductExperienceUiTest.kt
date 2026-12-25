package io.weave.client.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsProperties
import java.util.Locale
import android.view.KeyEvent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.*
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Product states and callbacks only; never starts VPN, grants permissions or contacts endpoints. */
class ProductExperienceUiTest {
    @get:Rule val compose = createComposeRule()
    private fun label(source: String) = localizeWeaveText(source, WeaveLanguage.ENGLISH)

    private fun home(state: DashboardState, onConnect: () -> Unit = {}, onExit: () -> Unit = {}) {
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                WeaveTheme {
                    HomeScreen({}, state, onConnect = onConnect, onModeSelected = {},
                        onDefaultRouteClick = onExit, onMoreClick = {}, onIpQuality = {},
                        contentPadding = PaddingValues(0.dp))
                }
            }
        }
    }

    @Test fun unavailableCoreCannotStartConnection() {
        var calls = 0
        home(DashboardState(coreAvailable = false), onConnect = { calls++ })
        compose.onNodeWithContentDescription(label("连接")).assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, calls) }
    }

    @Test fun invalidExitOffersSelectionInsteadOfAnotherFailedConnection() {
        var selected = 0
        home(DashboardState(coreAvailable = true,
            defaultRouteTarget = RouteTarget(RouteKind.BLOCK, "出口已失效，请重新选择")),
            onExit = { selected++ })
        compose.onNodeWithContentDescription(label("选择出口")).performClick()
        compose.onNodeWithContentDescription(label("连接")).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, selected) }
        capture("home-invalid-exit")
    }

    @Test fun connectionFailureShowsReasonAndWorkingRetryAndExitActions() {
        var retries = 0
        var selected = 0
        home(DashboardState(connectionState = ConnectionState.ERROR, coreAvailable = true,
            connectionFailure = "Fixture: configuration rejected"),
            onConnect = { retries++ }, onExit = { selected++ })
        compose.onNodeWithText("Fixture: configuration rejected").assertIsDisplayed()
        compose.onNodeWithContentDescription(label("重试连接")).performClick()
        compose.onNodeWithText(label("更换出口")).performClick()
        compose.runOnIdle { assertEquals(1, retries); assertEquals(1, selected) }
        capture("home-error")
    }

    @Test fun connectingCannotBeSubmittedTwice() {
        home(DashboardState(connectionState = ConnectionState.CONNECTING, coreAvailable = true))
        compose.onNode(hasContentDescription(label("正在连接")) and hasClickAction()).assertIsNotEnabled()
        capture("home-connecting")
    }

    @Test fun emptySubscriptionsExposeEveryImportCallback() {
        var migrated = 0; var transferred = 0
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                WeaveTheme {
                    SubscriptionsScreen(emptyList(), emptyList(), {}, { migrated++ },
                        { transferred++ }, SubscriptionRefreshState(), {}, {}, PaddingValues(0.dp))
                }
            }
        }
        compose.onNodeWithText(label("添加订阅")).performClick()
        compose.onNodeWithText(label("从其他客户端迁移")).performScrollTo().performClick()
        compose.onNodeWithText(label("添加订阅")).performClick()
        compose.onNodeWithText(label("订阅互传")).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, migrated); assertEquals(1, transferred) }
    }

    @Test fun failedRefreshCanRetryAndLoadingRemovesRetryAction() {
        var retries = 0
        val state = mutableStateOf(SubscriptionRefreshState(failed = 1, message = "Fixture: unavailable"))
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                WeaveTheme {
                    SubscriptionsScreen(emptyList(), emptyList(), {}, {}, {}, state.value,
                        { retries++ }, {}, PaddingValues(0.dp))
                }
            }
        }
        compose.onNodeWithText(label("重试")).performClick()
        compose.runOnIdle { assertEquals(1, retries) }
        capture("subscriptions-error")
        compose.runOnIdle { state.value = SubscriptionRefreshState(running = true, total = 2, completed = 1) }
        compose.onNodeWithText(label("重试")).assertDoesNotExist()
        capture("subscriptions-loading")
    }

    @Test fun germanLargeTypeHomeRendersAcrossAllEightPalettes() {
        val palette = mutableStateOf(WeavePalette.MINIMAL_LIGHT)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.GERMAN,
                LocalDensity provides Density(density, fontScale = 1.3f)) {
                WeaveTheme(palette = palette.value) {
                    Surface(Modifier.fillMaxSize()) {
                        HomeScreen({}, DashboardState(coreAvailable = true, connectionState = ConnectionState.ERROR),
                            onConnect = {}, onModeSelected = {}, onDefaultRouteClick = {}, onMoreClick = {},
                            onIpQuality = {}, contentPadding = PaddingValues(0.dp))
                    }
                }
            }
        }
        WeavePalette.entries.forEach { value ->
            compose.runOnIdle { palette.value = value }
            // Retry is the capsule's primary action; the exit change lives on the issue surface,
            // which scrolls clear of the pinned capsule at large type.
            compose.onNode(
                hasContentDescription(localizeWeaveText("重试连接", WeaveLanguage.GERMAN)) and
                    hasAnyAncestor(hasTestTag("home-capsule")),
            ).assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText(localizeWeaveText("更换出口", WeaveLanguage.GERMAN))
                .performScrollTo().assertIsDisplayed().assertIsEnabled()
            capture("home-german-large-${value.name.lowercase()}")
        }
    }

    @Test fun guardHasOneBootSwitchAndAnExpandableDeviceGuide() {
        val boot = mutableStateOf(false)
        var changes = 0
        compose.setContent {
            WeaveTheme {
                ConnectionGuardDialog(boot.value, true, { changes++; boot.value = it }, {}, {})
            }
        }
        compose.onNodeWithTag("guard-boot").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithTag("guard-boot").assertIsOn()
        compose.onNodeWithTag("guard-guide").performScrollTo().performClick()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(context.getString(io.weave.client.R.string.guard_limits))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("guard-guide").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(io.weave.client.R.string.guard_limits)).assertDoesNotExist()
        compose.onNodeWithTag("guard-boot").performScrollTo().assertIsOn()
        assertEquals(1, changes)
    }

    @Test fun protectionIndicatorIdentifiesOnlyTheEnabledControls() {
        val preferences = mutableStateOf(NetworkPreferences(reconnectAfterBoot = true, blockUdpStun = false))
        compose.setContent { settings(preferences = preferences.value) }
        val protection = compose.onNodeWithTag("settings-jump-protection").performScrollTo().assertIsDisplayed()
        protection.assert(hasStateDescription(label("重启解锁后尝试重连")))
        compose.runOnIdle {
            preferences.value = preferences.value.copy(reconnectAfterBoot = false, blockUdpStun = true)
        }
        protection.assert(hasStateDescription(label("阻止 UDP STUN")))
        compose.runOnIdle { preferences.value = preferences.value.copy(blockUdpStun = false) }
        protection.assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.StateDescription))
    }

    @Test fun switchingSiblingCategoriesKeepsOneLevelOfBackAndPaletteIsDirectlyReachable() {
        compose.setContent { settings() }
        compose.onNodeWithTag("settings-jump-connection-advanced").performScrollTo().performClick()
        compose.onNodeWithTag("settings-jump-connection-advanced").assertIsSelected()
        compose.onNodeWithTag("settings-jump-diagnostics").performScrollTo().performClick()
        compose.onNodeWithTag("settings-jump-diagnostics").assertIsSelected()
        scrollSettings("内核日志").assertIsDisplayed()
        compose.onNodeWithTag("settings-jump-appearance").performScrollTo().performClick()
        compose.onNodeWithTag("settings-jump-appearance").assertIsSelected()
        compose.onNodeWithTag("settings-swatch-MINIMAL_DARK").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings-swatch-MINIMAL_SYSTEM").assertDoesNotExist()
        compose.onNodeWithTag("settings-jump-connection-advanced").performScrollTo().performClick()
        scrollSettings("DNS").assertIsDisplayed()
        compose.onNodeWithTag("settings-category-back").assertDoesNotExist()
    }

    @Test fun configurationOverrideAndDuplicatesOpenFromTheSettingsTheyBelongTo() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val opened = mutableListOf<RoutingTool>()
        compose.setContent { settings(onTool = opened::add) }
        compose.onNodeWithTag("settings-jump-routing").performScrollTo().performClick()
        scrollSettings("路由优先级").performClick()
        compose.onNodeWithText(app.getString(RoutingTool.OVERRIDE.title)).performClick()
        compose.onNodeWithTag("settings-jump-connection-advanced").performScrollTo().performClick()
        scrollSettings("策略组范围").performClick()
        compose.onNodeWithText(app.getString(RoutingTool.DUPLICATES.title)).performClick()
        compose.runOnIdle { assertEquals(listOf(RoutingTool.OVERRIDE, RoutingTool.DUPLICATES), opened) }
    }

    @Test fun compactSettingsFitAndTabDragsCanBeCancelled() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val resources = app.createConfigurationContext(
            Configuration(app.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) },
        ).resources
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f), LocalResources provides resources) {
                // A 360 × 720dp handset with 140dp reserved for system bars and the dock.
                val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                Box(Modifier.requiredSize(360.dp, 580.dp + top)) {
                    settings(language = WeaveLanguage.SIMPLIFIED_CHINESE, notificationsEnabled = false)
                }
            }
        }
        val keys = listOf("connection-advanced", "routing", "protection", "diagnostics", "appearance", "data", "help")
        keys.forEach { key ->
            compose.onNodeWithTag("settings-jump-$key").performClick().assertIsSelected()
            // Measured against the strip: this page is wider than the screen of a small emulator.
            val tab = compose.onNodeWithTag("settings-jump-$key").getUnclippedBoundsInRoot()
            val track = compose.onNodeWithTag("settings-tabs").getUnclippedBoundsInRoot()
            assertTrue("$key leaves the strip", tab.left >= track.left && tab.right <= track.right)
        }
        compose.onNodeWithTag("settings-jump-connection-advanced").performClick()
        val strip = compose.onNodeWithTag("settings-tabs")
        val left = strip.fetchSemanticsNode().boundsInRoot.left
        fun tabCenter(key: String) =
            compose.onNodeWithTag("settings-jump-$key").fetchSemanticsNode().boundsInRoot.center.x - left
        val start = tabCenter("connection-advanced")
        val target = tabCenter("appearance")
        strip.performTouchInput { swipe(Offset(start, centerY), Offset(target, centerY)) }
        compose.onNodeWithTag("settings-jump-appearance").assertIsSelected()
        strip.performTouchInput {
            down(Offset(target, centerY))
            moveTo(Offset(start, centerY))
            cancel()
        }
        compose.onNodeWithTag("settings-jump-appearance").assertIsSelected()
        compose.onNodeWithTag("settings-swatch-MINIMAL_LIGHT").assertIsDisplayed()
    }

    @Test fun settingsRestoresCategoryAndSearchScrollWithoutTreatingRestoreAsNavigation() {
        val restore = StateRestorationTester(compose)
        restore.setContent {
            Box(Modifier.requiredSize(320.dp, 270.dp)) { settings() }
        }
        val list = compose.onNodeWithTag("settings-list")
        fun offset(): Float {
            val axis = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            return compose.runOnIdle { axis.value() }
        }
        fun verifyRestore() {
            list.performScrollToIndex(2)
            check(offset() > 0f) { "Fixture did not actually scroll" }
            restore.emulateSavedInstanceStateRestore()
            check(offset() > 0f) { "Recreating settings unexpectedly reset the viewport" }
        }
        verifyRestore()
        compose.onNodeWithTag("settings-jump-routing").performClick()
        assertEquals(0f, offset(), 0f)
        compose.onNodeWithTag("settings-search").performTextReplacement("e")
        verifyRestore()
        list.performScrollToIndex(0)
        compose.onNodeWithTag("settings-search").assertTextContains("e")
    }

    @Test fun advancedSettingsStayReachableAndExpandedAfterStateRestore() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { settings() }
        compose.onNodeWithTag("settings-jump-connection-advanced").performScrollTo().performClick()
        scrollSettings("直连应用绕过 VPN").assertIsDisplayed()
        capture("settings-advanced")
        restoration.emulateSavedInstanceStateRestore()
        scrollSettings("直连应用绕过 VPN").assertIsDisplayed()
    }

    @Test fun dismissingDnsDialogCancelsItsForegroundProbe() {
        var cancelled = 0
        compose.setContent { settings { cancelled++ } }
        scrollSettings("DNS").performClick()
        compose.onNodeWithTag("dns-path").assertIsDisplayed()
        compose.onNodeWithContentDescription(label("返回")).performClick()
        compose.waitUntil(5_000) { cancelled == 1 }
    }

    @Test fun androidBackRetiresDnsChildPanelWithoutClosingSettingsOrCancellingProbe() {
        var cancelled = 0
        val probe = mutableStateOf(DnsProbeState())
        compose.setContent {
            settings(
                probeState = probe.value,
                onProbe = { probe.value = DnsProbeState(running = true) },
                onCancel = { cancelled++ },
            )
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun pressAndroidBack() {
            // The key goes to the focused window, and a page or sheet that just opened gets focus a moment later.
            compose.waitForIdle()
            instrumentation.uiAutomation.waitForIdle(400, 5_000)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()
        }
        fun backTo(tag: String) {
            pressAndroidBack()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        }

        scrollSettings("DNS").performClick()
        compose.onNodeWithTag("dns-path").assertIsDisplayed()
        for (entry in listOf(DnsProfile.CUSTOM.label, "解析协议", "解析策略")) {
            compose.onNodeWithText(label(entry)).performScrollTo().performClick()
            backTo("dns-path")
            compose.runOnIdle { assertEquals(0, cancelled) }
        }
        compose.onNodeWithTag("dns-probe-open").performClick()
        compose.onNodeWithText(label("检测全部 DNS")).performScrollTo().performClick()
        compose.onNodeWithText(label("检测中…")).assertIsDisplayed()
        pressAndroidBack()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(label("检测中…")).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(0, cancelled) }
        pressAndroidBack()
        compose.waitUntil(5_000) { cancelled == 1 }
        compose.onNodeWithTag("dns-path").assertDoesNotExist()
        scrollSettings("DNS").assertIsDisplayed()
    }

    private fun scrollSettings(source: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText(label(source)))
        return compose.onNodeWithText(label(source))
    }

    @androidx.compose.runtime.Composable
    private fun settings(
        probeState: DnsProbeState = DnsProbeState(),
        onProbe: () -> Unit = {},
        preferences: NetworkPreferences = NetworkPreferences(),
        language: WeaveLanguage = WeaveLanguage.ENGLISH,
        notificationsEnabled: Boolean = true,
        onTool: (RoutingTool) -> Unit = {},
        onCancel: () -> Unit = {},
    ) {
        CompositionLocalProvider(LocalWeaveLanguage provides language) {
            WeaveTheme {
                SettingsScreen(preferences, language, probeState, PaddingValues(0.dp),
                    notificationsEnabled = notificationsEnabled,
                    onOpenVpnSettings = {}, onAutomaticStrategySelected = {}, onStrategyScopeSelected = {},
                    onDnsTransportSelected = {}, onDnsProfileSelected = {}, onDnsRoutingModeSelected = {},
                    onCustomDnsEndpointSaved = { _, done -> done(null) }, onProbeDnsProviders = onProbe, onIpv6ModeSelected = {},
                    onBlockUdpStunChanged = {}, onDomesticDirectChanged = {}, onPaletteSelected = {},
                    onLanguageSelected = {}, onShowVpnDisclosure = {}, onOpenPrivacyObservatory = {},
                    onOpenRecoveryCenter = {}, onOpenPolicyPacks = {}, onOpenLocalRouteRules = {},
                    onCancelDnsProbe = onCancel, onOpenRoutingTool = onTool)
            }
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(app.getExternalFilesDir(null), "qa/states").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
