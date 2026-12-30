package io.weave.client.ui

import android.graphics.Bitmap
import android.content.res.Configuration
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.WeaveLanguage
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

/** Renders the production Settings screen with default preferences; nothing is persisted. */
class SettingsScreenUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun landscapeSearchFitsAboveKeyboardWith82DpOfUsableHeight() {
        var query by mutableStateOf("dns")
        var opened = false
        compose.setContent {
            // R4: 1136 × 640 at 2x; horizontal cutout 97px; IME starts at 220px, status ends at 56px.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                CompositionLocalProvider(
                    LocalWeaveLanguage provides WeaveLanguage.ENGLISH,
                    LocalDensity provides Density(constraints.maxWidth / 519f, fontScale = 1f),
                ) {
                    WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                        Box(Modifier.fillMaxWidth().height(82.dp).testTag("ime-safe").padding(top = 4.dp)) {
                            SettingsSearchRow(query, { query = it }, onSearch = {}, inlineResult = {
                                Box(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal)) {
                                    LinkSetting(Icons.Rounded.Dns, "DNS", "Automatic") { opened = true }
                                }
                            })
                        }
                    }
                }
            }
        }
        val safe = compose.onNodeWithTag("ime-safe").fetchSemanticsNode().boundsInRoot
        val field = compose.onNodeWithTag("settings-search").assertIsDisplayed()
        val clear = compose.onNodeWithContentDescription("Clear search").assertIsDisplayed()
        val dns = compose.onNodeWithText("DNS").assertIsDisplayed()
        for (node in listOf(field, clear, dns)) {
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("Clipped control: $bounds in $safe", bounds.top >= safe.top && bounds.bottom <= safe.bottom &&
                bounds.height >= safe.width * 48f / 519f - 1f)
        }
        assertTrue(field.fetchSemanticsNode().boundsInRoot.right <= dns.fetchSemanticsNode().boundsInRoot.left)
        dns.performClick()
        clear.performClick()
        compose.runOnIdle { assertTrue(opened); assertEquals("", query) }
    }

    @Test fun updateWebsiteIsReachableInHelpAndRequiresAnExplicitTap() {
        val launched = mutableListOf<String>()
        val attempted = mutableListOf<String>()
        val notices = mutableListOf<String>()
        var reject = false
        var inAppUpdates = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resources = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) },
        ).resources
        val title = resources.getString(io.weave.client.R.string.settings_update_home)
        val unavailable = resources.getString(io.weave.client.R.string.settings_update_home_unavailable)
        val destination = "https://sundaysebasidian-byte.github.io/weave-client/"
        val links = object : UriHandler {
            override fun openUri(uri: String) {
                attempted += uri
                if (reject) throw IllegalArgumentException("No registered URI handler")
                launched += uri
            }
        }
        compose.setContent {
            CompositionLocalProvider(
                LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE,
                LocalResources provides resources,
                LocalUriHandler provides links,
                LocalDialogNotice provides WeaveNotice { notices += it },
            ) {
                WeaveTheme(palette = WeavePalette.MINIMAL_LIGHT) {
                    Surface(Modifier.fillMaxSize()) {
                        SettingsScreen(NetworkPreferences(), WeaveLanguage.SIMPLIFIED_CHINESE,
                            DnsProbeState(), PaddingValues(0.dp), onOpenVpnSettings = {},
                            onAutomaticStrategySelected = {}, onStrategyScopeSelected = {},
                            onDnsTransportSelected = {}, onDnsProfileSelected = {},
                            onDnsRoutingModeSelected = {}, onCustomDnsEndpointSaved = { _, done -> done(null) },
                            onProbeDnsProviders = {}, onIpv6ModeSelected = {}, onBlockUdpStunChanged = {},
                            onDomesticDirectChanged = {}, onPaletteSelected = {}, onLanguageSelected = {},
                            onShowVpnDisclosure = {}, onOpenPrivacyObservatory = {}, onOpenRecoveryCenter = {},
                            onOpenPolicyPacks = {}, onOpenLocalRouteRules = {},
                            onOpenAppUpdates = { inAppUpdates++ })
                    }
                }
            }
        }
        compose.onNodeWithText(title).assertDoesNotExist()
        compose.onNodeWithTag("settings-jump-help").performScrollTo().performClick()
        // A tab may be selected while a neighboring page is still in the viewport.
        compose.waitUntil(10_000) {
            val tab = compose.onAllNodes(hasTestTag("settings-jump-help") and isSelected())
                .fetchSemanticsNodes().singleOrNull()
            val pager = compose.onAllNodesWithTag("settings-pager").fetchSemanticsNodes().singleOrNull()
            val row = compose.onAllNodesWithText(title).fetchSemanticsNodes().singleOrNull()
            tab != null && pager != null && row != null && row.root != null && row.root === pager.root &&
                row.size.width > 0 && pager.size.width > 0 &&
                row.positionInRoot.x >= pager.positionInRoot.x - 1f &&
                row.positionInRoot.x + row.size.width <= pager.positionInRoot.x + pager.size.width + 1f
        }
        compose.onNodeWithTag("settings-jump-help").assertIsSelected()
        val row = compose.onNodeWithText(title)
        row.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.runOnIdle { assertEquals(emptyList<String>(), attempted) }
        row.performClick()
        compose.runOnIdle { assertEquals(listOf(destination), launched); assertEquals(0, inAppUpdates) }

        val search = compose.onNodeWithTag("settings-search")
        search.performTextInput("更新主")
        compose.onNodeWithText(title).assertExists()
        compose.onNodeWithText("应用更新").assertDoesNotExist()
        search.performImeAction()
        // Search/Enter must not send the user to an external website.
        compose.runOnIdle { assertEquals(listOf(destination), attempted); reject = true }
        row.performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(destination, destination), attempted)
            assertEquals(listOf(destination), launched)
            assertEquals(listOf(unavailable), notices)
            assertEquals(0, inAppUpdates)
        }
    }

    @Test fun searchNarrowsEveryGroupAndSwatchesApplyAPalette() {
        val palettes = mutableListOf<WeavePalette>()
        val openedAppUpdates = mutableListOf<Int>()
        var appUpdateRevision by mutableStateOf(0)
        var disclosures = 0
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
                        SettingsScreen(NetworkPreferences(weavePalette = palette), WeaveLanguage.SIMPLIFIED_CHINESE, DnsProbeState(), PaddingValues(0.dp),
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
        compose.onNodeWithTag("settings-jump-connection-advanced").assertIsSelected()
        compose.onNodeWithTag("settings-about").assertDoesNotExist()
        compose.onNodeWithTag("settings-category-connection-advanced").assertDoesNotExist()
        compose.onNodeWithText("应用更新").assertDoesNotExist()
        capture("settings")
        val pages = compose.onNodeWithTag("settings-pager")
        pages.performTouchInput { swipeLeft() }
        compose.onNodeWithTag("settings-jump-routing").assertIsSelected()
        pages.performTouchInput { swipeRight() }
        compose.onNodeWithTag("settings-jump-connection-advanced").assertIsSelected()
        compose.onNodeWithTag("settings-jump-help").performScrollTo().assertIsDisplayed()
            .assertWidthIsAtLeast(38.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("应用更新").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("开源许可与第三方组件").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Weave").assertExists()
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
        )
        compose.onNodeWithText("减弱引导动画").performScrollTo().assertIsDisplayed()
        // The data path explanation is part of the security page instead of a second entry.
        compose.onNodeWithTag("settings-jump-protection").performScrollTo().performClick()
        compose.onNodeWithText("应用锁").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("安全与隐私").performScrollTo().performClick()
        compose.onNodeWithText("VPN 数据路径说明").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, disclosures) }
        capture("settings-about")
        compose.onNodeWithTag("settings-jump-appearance").performScrollTo().performClick()
        // A tab can be selected while the neighboring pager page is still being laid out.
        // Wait for the actual horizontally placed row; its vertical scrolling is the next action.
        compose.waitUntil(10_000) {
            val tab = compose.onAllNodes(hasTestTag("settings-jump-appearance") and isSelected())
                .fetchSemanticsNodes().singleOrNull()
            val pager = compose.onAllNodesWithTag("settings-pager").fetchSemanticsNodes().singleOrNull()
            val row = compose.onAllNodesWithText("桌面快捷方式").fetchSemanticsNodes().singleOrNull()
            tab != null && pager != null && row != null &&
                row.root != null && row.root === pager.root &&
                row.size.width > 0 && pager.size.width > 0 &&
                row.positionInRoot.x >= pager.positionInRoot.x - 1f &&
                row.positionInRoot.x + row.size.width <= pager.positionInRoot.x + pager.size.width + 1f
        }
        compose.waitForIdle()
        compose.onNodeWithTag("settings-jump-appearance").assertIsSelected().assertContentDescriptionEquals("外观与语言")
        val shortcut = compose.onNodeWithText("桌面快捷方式")
        shortcut.performScrollTo()
        compose.waitUntil(10_000) { shortcut.isDisplayed() }
        shortcut.assertIsDisplayed()
        compose.onNodeWithText("极简风").assertDoesNotExist()
        compose.onNodeWithText("艺术风").assertDoesNotExist()
        compose.onNodeWithTag("settings-swatch-MINIMAL_SYSTEM").assertDoesNotExist()
        compose.onNodeWithTag("settings-swatch-MINIMAL_LIGHT").assertIsSelected()
        compose.onNodeWithTag("settings-swatch-WATER_LILIES").performScrollTo()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("settings-swatch-WATER_LILIES").assertIsSelected()
        compose.onNodeWithText("跟随系统外观").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(WeavePalette.WATER_LILIES), palettes) }
        compose.onNodeWithTag("settings-swatch-MINIMAL_DARK").performScrollTo().performClick()
        compose.onNodeWithTag("settings-swatch-MINIMAL_DARK").assertIsSelected()
        compose.runOnIdle {
            assertEquals(listOf(WeavePalette.WATER_LILIES, WeavePalette.MINIMAL_DARK), palettes)
        }
        compose.onNodeWithText("跟随系统外观").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(WeavePalette.MINIMAL_SYSTEM, palettes.last()) }
        compose.onNodeWithTag("settings-swatch-MINIMAL_DARK").performScrollTo().performClick()
        compose.runOnIdle { backDispatcher.onBackPressed() }
        compose.onNodeWithTag("settings-jump-connection-advanced").assertIsSelected()
        compose.onNodeWithTag("settings-list").performScrollToIndex(0)
        capture("settings-dark")

        // Searching spans all categories, regardless of the selected tab.
        compose.onNodeWithTag("settings-search").performTextInput("vpn")
        compose.onNodeWithText("直连应用绕过 VPN").assertIsDisplayed()
        compose.onNodeWithText("语言").assertDoesNotExist()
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
        for ((term, entry) in listOf("biometric" to "应用锁", "shortcut" to "桌面快捷方式")) {
            compose.onNodeWithTag("settings-search").performTextInput(term)
            compose.onNodeWithText(entry).assertExists()
            compose.onNodeWithTag("settings-search").performTextClearance()
        }
        // Search still indexes both the information page and the separate help category.
        compose.onNodeWithTag("settings-search").performTextInput("关于")
        compose.onNodeWithText("应用更新").assertExists()
        compose.onNodeWithText("减弱引导动画").assertDoesNotExist()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("guide")
        compose.onNodeWithText(zhResources.getString(io.weave.client.R.string.usage_guide)).assertExists()
        compose.onNodeWithText("应用更新").assertDoesNotExist()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("VPN 数据路径")
        compose.onNodeWithText("安全与隐私").assertExists()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("更新　应用")
        compose.onNodeWithText("应用更新").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("语言").assertDoesNotExist()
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
        // The category control remains reachable above the scrolled contents.
        compose.onNodeWithText("DNS").assertIsDisplayed()
        // The nearest scrollable ancestor is the horizontal pager. Exercise an actual vertical
        // drag of the list, including dismissal of the keyboard when the search field is empty.
        compose.onNodeWithTag("settings-list").performTouchInput { swipeUp() }
        val toggle = compose.onNodeWithText("直连应用绕过 VPN").assertIsDisplayed()
        val tabs = compose.onNodeWithTag("settings-tabs").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Pinned tabs overlap toggle", tabs.bottom <= toggle.fetchSemanticsNode().boundsInRoot.top)
        capture("settings-category-dark")
        compose.onNodeWithTag("settings-jump-appearance").performScrollTo().performClick()
        compose.onNodeWithTag("settings-jump-appearance").assertIsSelected()
        compose.onNodeWithTag("settings-jump-diagnostics").performScrollTo().performClick()
        compose.onNodeWithTag("settings-jump-diagnostics").assertIsSelected()
        compose.runOnIdle { backDispatcher.onBackPressed() }
        compose.onNodeWithTag("settings-jump-connection-advanced").assertIsSelected()
        compose.onNodeWithText("DNS").assertIsDisplayed()
        compose.onNodeWithTag("settings-search").performTextInput("睡莲")
        compose.onNodeWithText("外观").performScrollTo().performClick()
        compose.onNodeWithTag("settings-jump-appearance").assertIsSelected()
        compose.onNodeWithTag("settings-swatch-WATER_LILIES").performScrollTo().assertIsDisplayed()
    }
}
