package io.weave.client.ui

import android.graphics.Bitmap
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
import androidx.compose.ui.test.assertIsDisplayed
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

/** Renders the production Settings screen with default preferences; nothing is persisted. */
class SettingsScreenUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun searchNarrowsEveryGroupAndSwatchesApplyAPalette() {
        val palettes = mutableListOf<WeavePalette>()
        val openedAppUpdates = mutableListOf<Int>()
        var appUpdateRevision by mutableStateOf(0)
        var palette by mutableStateOf(WeavePalette.MINIMAL_LIGHT)
        val openedLinks = mutableListOf<String>()
        val root = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(root.getExternalFilesDir(null), "qa/settings").apply { mkdirs() }
        compose.setContent {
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
                        val revision = appUpdateRevision
                        SettingsScreen(NetworkPreferences(weavePalette = palette), WeaveLanguage.SIMPLIFIED_CHINESE, DnsProbeState(), PaddingValues(0.dp),
                            onOpenVpnSettings = {}, onAutomaticStrategySelected = {}, onStrategyScopeSelected = {},
                            onDnsTransportSelected = {}, onDnsProfileSelected = {}, onDnsRoutingModeSelected = {},
                            onCustomDnsEndpointSaved = { _, done -> done(null) }, onProbeDnsProviders = {}, onIpv6ModeSelected = {},
                            onBlockUdpStunChanged = {}, onDomesticDirectChanged = {}, onPaletteSelected = { palettes += it; palette = it },
                            onLanguageSelected = {}, onShowVpnDisclosure = {}, onOpenPrivacyObservatory = {},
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

        compose.onNodeWithText("外观与语言").assertIsDisplayed()
        capture("settings")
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
        capture("settings-dark")

        // A match inside a folded advanced group shows without expanding it.
        compose.onNodeWithTag("settings-search").performTextInput("vpn")
        compose.onNodeWithText("直连应用绕过 VPN").assertIsDisplayed()
        compose.onNodeWithText("语言").assertDoesNotExist()
        capture("settings-search")

        compose.onNodeWithContentDescription("清除搜索")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("外观与语言").assertIsDisplayed()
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
        // The guide's motion switch now sits on the About page, beside the guide itself.
        compose.onNodeWithTag("settings-search").performTextInput("关于")
        compose.onNodeWithText("减弱引导动画").assertExists()
        compose.onNodeWithTag("settings-search").performTextClearance()
        compose.onNodeWithTag("settings-search").performTextInput("zzz")
        compose.onNodeWithTag("settings-no-match").assertIsDisplayed()
        compose.onNodeWithTag("settings-search").performTextClearance()
        // "更多" rows push their page in; the back action returns to the main list.
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-category-connection-advanced"))
        compose.onNodeWithTag("settings-category-connection-advanced").performClick()
        compose.onNodeWithText("直连应用绕过 VPN").assertIsDisplayed()
        capture("settings-category-dark")
        compose.onNodeWithTag("settings-category-back").performClick()
        compose.onNodeWithTag("settings-category-connection-advanced").assertExists()
    }
}
