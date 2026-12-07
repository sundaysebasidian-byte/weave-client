package io.weave.client.ui

import android.graphics.Bitmap
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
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
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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

/** Renders the production Settings screen with default preferences; nothing is persisted. */
class SettingsScreenUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun searchNarrowsEveryGroupAndSwatchesApplyAPalette() {
        lateinit var back: OnBackPressedDispatcher
        val palettes = mutableListOf<WeavePalette>()
        val openedAppUpdates = mutableListOf<String>()
        var updateAction by mutableStateOf<() -> Unit>({ openedAppUpdates += "original" })
        var motionChanges = 0
        var palette by mutableStateOf(WeavePalette.MINIMAL_LIGHT)
        var constrainViewport by mutableStateOf(false)
        val openedLinks = mutableListOf<String>()
        val root = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(root.getExternalFilesDir(null), "qa/settings").apply { mkdirs() }
        compose.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            val links = object : UriHandler {
                override fun openUri(uri: String) { openedLinks += uri }
            }
            CompositionLocalProvider(
                LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE,
                LocalUriHandler provides links,
            ) {
                WeaveTheme(
                    palette = palette,
                    darkTheme = palette.forceDark,
                ) {
                    Surface(Modifier.fillMaxSize().testTag("qa-viewport")) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val bottomInset = if (constrainViewport) (maxHeight - 320.dp).coerceAtLeast(0.dp) else 0.dp
                            SettingsScreen(NetworkPreferences(weavePalette = palette), WeaveLanguage.SIMPLIFIED_CHINESE, DnsProbeState(), PaddingValues(bottom = bottomInset),
                                onOpenVpnSettings = {}, onAutomaticStrategySelected = {}, onStrategyScopeSelected = {},
                                onDnsTransportSelected = {}, onDnsProfileSelected = {}, onDnsRoutingModeSelected = {},
                                onCustomDnsEndpointSaved = { _, done -> done(null) }, onProbeDnsProviders = {}, onIpv6ModeSelected = {},
                                onBlockUdpStunChanged = {}, onDomesticDirectChanged = {}, onPaletteSelected = { palettes += it; palette = it },
                                onLanguageSelected = {}, onShowVpnDisclosure = {}, onOpenPrivacyObservatory = {},
                                onOpenRecoveryCenter = {}, onOpenPolicyPacks = {}, onOpenLocalRouteRules = {},
                                onOpenAppUpdates = updateAction, onQuickStartMotionChanged = { motionChanges++ })
                        }
                    }
                }
            }
        }
        fun capture(name: String) = File(output, "$name.png").outputStream().use {
            compose.onNodeWithTag("qa-viewport").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }

        val list = compose.onNodeWithTag("settings-list")
        val openSearch = compose.onNodeWithTag("settings-open-search")
        val search = compose.onNodeWithTag("settings-search")
        fun openSection(name: String) {
            list.performScrollToNode(hasText(name))
            compose.onNodeWithText(name).performClick()
        }
        fun returnToDirectory() {
            compose.onNodeWithTag("settings-category-back").performClick()
        }

        compose.onNodeWithTag("settings-overview").assertIsDisplayed()
        openSearch.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        capture("settings")
        openSection("外观与语言")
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
        capture("settings-category")
        returnToDirectory()

        // The directory retains its scroll anchor when a category, then search, is opened.
        compose.runOnIdle { constrainViewport = true }
        val directoryRow = compose.onNodeWithText("连接进阶")
        list.performScrollToNode(hasText("连接进阶"))
        val beforeCategory = directoryRow.fetchSemanticsNode().boundsInRoot
        directoryRow.performClick()
        val direct = compose.onNodeWithText("直连应用绕过 VPN")
        val proxy = compose.onNodeWithText("系统 HTTP 代理")
        proxy.performScrollTo()
        assertTrue(list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
        val beforeSearch = proxy.fetchSemanticsNode().boundsInRoot
        openSearch.performClick()
        search.performTextInput("VPN　直连")
        direct.assertIsDisplayed()
        compose.onNodeWithTag("settings-search-back").performClick()
        proxy.assertIsDisplayed()
        assertEquals(beforeSearch, proxy.fetchSemanticsNode().boundsInRoot)
        returnToDirectory()
        directoryRow.assertIsDisplayed()
        assertEquals(beforeCategory, directoryRow.fetchSemanticsNode().boundsInRoot)

        compose.runOnIdle { constrainViewport = false }
        list.performScrollToIndex(0)
        capture("settings-dark")
        openSearch.performClick()
        search.performTextInput("vpn")
        direct.assertIsDisplayed()
        compose.onNodeWithText("语言").assertDoesNotExist()
        capture("settings-search")
        search.performImeAction()
        search.assertIsNotFocused()
        compose.runOnIdle { back.onBackPressed() }
        search.assertDoesNotExist()
        compose.onNodeWithTag("settings-overview").assertIsDisplayed()
        openSearch.performClick()
        search.performTextInput("VPN　直连")
        direct.assertIsDisplayed()
        compose.onNodeWithContentDescription("清除搜索")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        search.assertIsFocused()
        direct.assertDoesNotExist()
        search.performTextInput("DNS")
        compose.onNodeWithText("引导 DNS").assertIsDisplayed()
        compose.onNodeWithText("Weave Share").assertDoesNotExist()
        compose.onNodeWithText("自动节点策略").assertDoesNotExist()
        compose.onNodeWithText("自动更新订阅").assertDoesNotExist()
        search.performTextClearance()
        search.performTextInput("DNS 与连接")
        compose.onNodeWithText("Weave Share").assertExists()
        search.performTextClearance()
        search.performTextInput("DNS 引导")
        compose.onNodeWithText("引导 DNS").assertIsDisplayed()
        compose.onNodeWithText("系统 HTTP 代理").assertDoesNotExist()
        search.performTextClearance()
        search.performTextInput("连接进阶 DNS")
        compose.onNodeWithText("引导 DNS").assertIsDisplayed()
        compose.onNodeWithText("系统 HTTP 代理").assertDoesNotExist()
        search.performTextClearance()
        // Use a prefix so the editable search node cannot also match the exact result title.
        compose.onNodeWithTag("settings-search").performTextInput("应用更")
        compose.onNodeWithText("自动更新订阅").assertDoesNotExist()
        compose.runOnIdle { updateAction = { openedAppUpdates += "latest" } }
        // Keyboard search must use the latest callback even though no preference changed.
        search.assertIsFocused().performImeAction()
        search.assertIsNotFocused()
        compose.runOnIdle { assertEquals(listOf("latest"), openedAppUpdates) }
        search.performClick()
        compose.onNodeWithText("应用更新").assertIsDisplayed().performClick()
        search.assertIsNotFocused()
        compose.runOnIdle { assertEquals(listOf("latest", "latest"), openedAppUpdates) }

        search.performClick()
        search.performTextClearance()
        search.performTextInput("GitH")
        search.assertIsFocused().performImeAction()
        search.assertIsFocused()
        compose.runOnIdle { assertEquals(emptyList<String>(), openedLinks) }
        compose.onNodeWithText("GitHub").performSemanticsAction(SemanticsActions.OnClick) { action -> check(action()) }
        search.assertIsNotFocused()
        compose.runOnIdle { assertEquals(listOf("https://github.com/sundaysebasidian-byte/weave-client"), openedLinks) }

        search.performClick()
        search.performTextClearance()
        search.performTextInput("减弱引导")
        search.assertIsFocused().performImeAction()
        search.assertIsFocused()
        compose.runOnIdle { assertEquals(0, motionChanges) }
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("外观与语")
        compose.onNodeWithText("语言").assertExists()
        compose.onNodeWithTag("settings-search").performTextClearance()
        // The guide's motion switch now sits on the About page, beside the guide itself.
        compose.onNodeWithTag("settings-search").performTextInput("关于")
        compose.onNodeWithText("减弱引导动画").assertExists()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("zzz")
        compose.onNodeWithTag("settings-no-match").assertIsDisplayed()
        search.assertIsFocused().performImeAction()
        search.assertIsFocused()
        compose.runOnIdle { back.onBackPressed() }
        search.assertDoesNotExist()
        compose.onNodeWithTag("settings-no-match").assertDoesNotExist()
        compose.onNodeWithTag("settings-overview").assertIsDisplayed()
    }
}
