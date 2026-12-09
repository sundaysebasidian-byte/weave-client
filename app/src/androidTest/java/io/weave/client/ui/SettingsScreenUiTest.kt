package io.weave.client.ui

import android.graphics.Bitmap
import android.content.res.Configuration
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.WeaveLanguage
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

/** Renders the production Settings screen with default preferences; nothing is persisted. */
class SettingsScreenUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun searchNarrowsEveryGroupAndSwatchesApplyAPalette() {
        val palettes = mutableListOf<WeavePalette>()
        val openedAppUpdates = mutableListOf<Int>()
        var appUpdateRevision by mutableStateOf(0)
        var disclosures = 0
        var bootReconnect by mutableStateOf(false)
        var palette by mutableStateOf(WeavePalette.MINIMAL_LIGHT)
        val openedLinks = mutableListOf<String>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val root = instrumentation.targetContext
        val zhResources = root.createConfigurationContext(
            Configuration(root.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) },
        ).resources
        val runName = InstrumentationRegistry.getArguments().getString("weaveQaRun") ?: "default"
        require(runName.matches(Regex("[a-z0-9-]+")))
        val output = File(root.getExternalFilesDir(null), "qa/settings/$runName").apply { mkdirs() }
        lateinit var backDispatcher: OnBackPressedDispatcher
        compose.setContent {
            val dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            SideEffect { backDispatcher = dispatcher }
            val links = object : UriHandler {
                override fun openUri(uri: String) { openedLinks += uri }
            }
            CompositionLocalProvider(
                LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE,
                LocalResources provides zhResources,
                LocalUriHandler provides links,
            ) {
                WeaveTheme(
                    palette = palette,
                    darkTheme = palette.forceDark,
                ) {
                    Surface(Modifier.fillMaxSize().testTag("qa-viewport")) {
                        val revision = appUpdateRevision
                        SettingsScreen(NetworkPreferences(weavePalette = palette, reconnectAfterBoot = bootReconnect), WeaveLanguage.SIMPLIFIED_CHINESE, DnsProbeState(), PaddingValues(0.dp),
                            onOpenVpnSettings = {}, onAutomaticStrategySelected = {}, onStrategyScopeSelected = {},
                            onDnsTransportSelected = {}, onDnsProfileSelected = {}, onDnsRoutingModeSelected = {},
                            onCustomDnsEndpointSaved = { _, done -> done(null) }, onProbeDnsProviders = {}, onIpv6ModeSelected = {},
                            onBlockUdpStunChanged = {}, onDomesticDirectChanged = {}, onPaletteSelected = { palettes += it; palette = it },
                            onLanguageSelected = {}, onShowVpnDisclosure = { disclosures++ }, onOpenPrivacyObservatory = {},
                            onOpenRecoveryCenter = {}, onOpenPolicyPacks = {}, onOpenLocalRouteRules = {},
                            onOpenAppUpdates = { openedAppUpdates += revision })
                    }
                }
            }
        }
        fun capture(name: String) = File(output, "$name.png").outputStream().use {
            compose.onNodeWithTag("qa-viewport").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }

        compose.onNodeWithText("DNS").assertIsDisplayed()
        compose.onNodeWithText("自动节点策略").assertIsDisplayed()
        compose.onNodeWithText("Weave Share").assertIsDisplayed()
        compose.onNodeWithText("自动更新订阅").assertIsDisplayed()
        compose.onNodeWithText("直连应用绕过 VPN").assertDoesNotExist()
        compose.onNodeWithText("应用更新").assertDoesNotExist()
        capture("settings")
        compose.onNodeWithTag("settings-about").assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("应用更新").assertIsDisplayed()
        compose.onNodeWithText("开源许可与第三方组件").assertIsDisplayed().performClick()
        compose.onNodeWithText("Weave").assertExists()
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
        )
        compose.onNodeWithText("VPN 数据路径说明").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, disclosures) }
        compose.onNodeWithText("减弱引导动画").assertDoesNotExist()
        capture("settings-about")
        compose.onNodeWithTag("settings-category-back").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-category-appearance"))
        compose.onNodeWithTag("settings-category-appearance").performClick()
        compose.onNodeWithTag("settings-swatch-WATER_LILIES").performScrollTo()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("外观").performScrollTo().performClick()
        compose.onNodeWithText("深色模式").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertEquals(listOf(WeavePalette.WATER_LILIES), palettes) }
        compose.onNodeWithText("外观").performClick()
        compose.onNodeWithText("深色模式").performClick()
        compose.runOnIdle {
            assertEquals(listOf(WeavePalette.WATER_LILIES, WeavePalette.MINIMAL_DARK), palettes)
        }
        compose.onNodeWithText("外观与语言").assertIsDisplayed()
        compose.onNodeWithTag("settings-category-back").performClick()
        // Return restores the hub near the appearance row instead of jumping to the top.
        compose.onNodeWithTag("settings-category-appearance").assertIsDisplayed()
        compose.onNodeWithTag("settings-list").performScrollToIndex(0)
        capture("settings-dark")

        // A match inside a folded advanced group shows without expanding it.
        compose.onNodeWithTag("settings-search").performTextInput("vpn")
        compose.onNodeWithText("直连应用绕过 VPN").assertIsDisplayed()
        compose.onNodeWithText("语言").assertDoesNotExist()
        compose.onNodeWithTag("settings-search").assertIsFocused()
        capture("settings-search")

        compose.onNodeWithContentDescription("清除搜索")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("DNS").assertIsDisplayed()
        // Use a prefix so the editable search node cannot also match the exact result title.
        compose.onNodeWithTag("settings-search").performTextInput("应用更")
        compose.onNodeWithText("自动更新订阅").assertDoesNotExist()
        // Verify the row action independently of touch injection while the keyboard is open.
        compose.onNodeWithText("应用更新").assertExists()
            .performSemanticsAction(SemanticsActions.OnClick) { action -> check(action()) }
        compose.runOnIdle {
            assertEquals(listOf(0), openedAppUpdates)
            appUpdateRevision = 1
        }
        // With a single match, the keyboard's search key opens it.
        compose.onNodeWithTag("settings-search").performImeAction()
        compose.runOnIdle { assertEquals(listOf(0, 1), openedAppUpdates) }
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("GitH")
        compose.onNodeWithTag("settings-search").performImeAction()
        compose.runOnIdle { assertEquals(emptyList<String>(), openedLinks) }
        compose.onNodeWithText("GitHub").performSemanticsAction(SemanticsActions.OnClick) { action -> check(action()) }
        compose.runOnIdle { assertEquals(listOf("https://github.com/sundaysebasidian-byte/weave-client"), openedLinks) }
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("外观与语")
        compose.onNodeWithText("语言").assertExists()
        compose.onNodeWithTag("settings-search").performTextClearance()
        // Search should match one actual row, not every row mentioned by the category summary.
        compose.onNodeWithTag("settings-search").performTextInput("ＤＮＳ　引导")
        compose.onNodeWithText("引导 DNS").assertIsDisplayed()
        compose.onNodeWithText("系统 HTTP 代理").assertDoesNotExist()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("ＤＮＳ")
        compose.onNodeWithText("引导 DNS").assertExists()
        compose.onNodeWithText("直连应用绕过 VPN").assertDoesNotExist()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("连接进阶")
        compose.onNodeWithText("自动更新订阅").assertExists()
        compose.onNodeWithTag("settings-search").performTextClearance()
        // Search still indexes both the information page and the separate help category.
        compose.onNodeWithTag("settings-search").performTextInput("关于")
        compose.onNodeWithText("VPN 数据路径说明").assertExists()
        compose.onNodeWithText("减弱引导动画").assertDoesNotExist()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("guide")
        compose.onNodeWithText(zhResources.getString(io.weave.client.R.string.usage_guide)).assertExists()
        compose.onNodeWithText("应用更新").assertDoesNotExist()
        compose.onNodeWithText("VPN 数据路径说明").assertDoesNotExist()
        listOf("许可证", "許可證", "版本", "版本號", "license", "version").forEach { query ->
            compose.onNodeWithTag("settings-search").performTextClearance()
            compose.onNodeWithTag("settings-search").performTextInput(query)
            compose.onNodeWithText("开源许可与第三方组件").assertIsDisplayed()
        }
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("引导动画")
        compose.onNodeWithText("减弱引导动画").assertExists()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("zzz")
        compose.onNodeWithTag("settings-no-match").assertIsDisplayed()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("　")
        compose.onNodeWithContentDescription("清除搜索").assertExists()
        compose.runOnIdle { backDispatcher.onBackPressed() }
        compose.onNodeWithContentDescription("清除搜索").assertDoesNotExist()
        // Directory rows push their page in; the back action returns to the main list.
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-category-connection-advanced"))
        compose.onNodeWithTag("settings-category-connection-advanced").performClick()
        compose.onNodeWithText("DNS").assertIsDisplayed()
        compose.onNodeWithText("直连应用绕过 VPN").performScrollTo().assertIsDisplayed()
        capture("settings-category-dark")
        // The visible Back action stays reachable while scrolled.
        compose.onNodeWithTag("settings-category-back").assertIsDisplayed().performClick()
        compose.onNodeWithTag("settings-category-connection-advanced").assertIsDisplayed()
        compose.runOnIdle { bootReconnect = true }
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-category-protection"))
        compose.onNodeWithTag("settings-category-protection")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "重启解锁后尝试重连"))
            .performClick()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "安全保护")).assertExists()
        compose.onNodeWithText("重启解锁后尝试重连").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("已开启").assertDoesNotExist()
        compose.onNodeWithTag("settings-category-back").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-category-connection-advanced"))
        // The app's Android back dispatcher must use the same navigation state.
        compose.onNodeWithTag("settings-category-connection-advanced").performClick()
        compose.onNodeWithText("DNS").assertIsDisplayed()
        compose.runOnIdle { backDispatcher.onBackPressed() }
        compose.onNodeWithTag("settings-category-connection-advanced").assertIsDisplayed()
    }
}
