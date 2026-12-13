package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import io.weave.client.domain.SubscriptionSourceKind
import io.weave.client.domain.WeaveLanguage
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Fake callbacks only: no ViewModel, import, permission or VPN. Compiled locally; device execution pending. */
class QuickStartUiTest {
    @get:Rule val compose = createComposeRule()
    private val step = mutableStateOf(QuickStartStep.IMPORT)
    private val hasNodes = mutableStateOf(false)
    private val hasProxy = mutableStateOf(false)
    private val connecting = mutableStateOf(false)
    private val connected = mutableStateOf(false)
    private val direct = mutableStateOf(false)
    private val reduced = mutableStateOf(true)
    private val palette = mutableStateOf(WeavePalette.MINIMAL_LIGHT)
    private val language = mutableStateOf(WeaveLanguage.ENGLISH)
    private val width = mutableStateOf(360)
    private val scale = mutableStateOf(1f)
    private val imported = mutableListOf<SubscriptionSourceKind>()
    private var primary = 0
    private var next = 0
    private var back = 0
    private var dismissed = 0
    private var activeDensity = 1f

    @Composable private fun Harness() {
        val device = LocalDensity.current
        val pixels = LocalConfiguration.current.screenWidthDp * device.density
        activeDensity = device.density
        CompositionLocalProvider(
            LocalWeaveLanguage provides language.value,
            LocalDensity provides Density(pixels / width.value, scale.value),
        ) {
            WeaveTheme(palette = palette.value) {
                QuickStartDialog(step.value, hasNodes.value, hasProxy.value, connected.value,
                    connecting.value, reduced.value, false, { reduced.value = it },
                    { primary++ }, { next++ }, { back++ }, { dismissed++ }, directMode = direct.value,
                    onImportSource = { imported += it })
            }
        }
    }
    private fun primary() = compose.onNodeWithTag("quick-start-primary")
    private fun start() = compose.setContent { Harness() }

    @Test fun narrowGuideTilesOpenOnlyTheChosenImportMethod() {
        width.value = 320
        scale.value = 1.5f
        start()
        val methods = listOf(SubscriptionSourceKind.REMOTE, SubscriptionSourceKind.QR_CODE, SubscriptionSourceKind.LOCAL_FILE)
        methods.forEach { source ->
            val button = if (source == SubscriptionSourceKind.REMOTE) primary()
                else compose.onNodeWithTag("subscription-add-${source.name}")
            button.performScrollTo().assertIsDisplayed().performClick()
        }
        compose.runOnIdle {
            assertEquals(methods, imported)
            assertEquals(0, primary)
        }
    }

    @Test fun openingAndTurningPagesDoNotPerformActions() {
        start()
        compose.runOnIdle { step.value = QuickStartStep.NODE }
        compose.runOnIdle { step.value = QuickStartStep.CONNECT }
        compose.runOnIdle { assertEquals(0, primary); assertEquals(0, dismissed) }
    }
    @Test fun explicitSkipBackAndReducedMotionCallbacksWork() {
        step.value = QuickStartStep.NODE
        start()
        compose.onNodeWithTag("quick-start-back").performClick()
        compose.onNodeWithTag("quick-start-motion").performScrollTo().performClick()
        compose.onNodeWithTag("quick-start-skip").performClick()
        compose.runOnIdle { assertEquals(1, back); assertEquals(1, dismissed); assertTrue(!reduced.value); assertEquals(0, primary) }
    }
    @Test fun busyConnectionIsDisabledAndConnectedActionFinishes() {
        step.value = QuickStartStep.CONNECT
        connecting.value = true
        start()
        primary().performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { connecting.value = false; connected.value = true }
        primary().performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, dismissed); assertEquals(0, primary) }
    }
    @Test fun directModeDoesNotOfferOrCelebrateAProxyConnection() {
        step.value = QuickStartStep.CONNECT
        direct.value = true
        language.value = WeaveLanguage.SIMPLIFIED_CHINESE
        start()
        compose.onNodeWithText("全局直连已选择，代理不会接管流量").assertIsDisplayed()
        compose.onNodeWithText("连接").assertDoesNotExist()
        compose.runOnIdle { connected.value = true }
        compose.onNodeWithText("一切就绪").assertDoesNotExist()
        primary().performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, dismissed); assertEquals(0, primary) }
    }

    @Test fun nodeNextIsAvailableOnlyWithAProxyChoice() {
        step.value = QuickStartStep.NODE
        start()
        compose.onNodeWithTag("quick-start-next").assertDoesNotExist()
        compose.runOnIdle { hasNodes.value = true; hasProxy.value = true }
        compose.onNodeWithTag("quick-start-next").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, next); assertEquals(0, primary) }
    }
    @Test fun narrowLargeTextThemesAndLanguagesKeepPrimaryActionReachable() {
        start()
        for (theme in listOf(WeavePalette.MINIMAL_LIGHT,WeavePalette.MINIMAL_DARK)) {
            for (widthDp in listOf(320,360)) for (fontScale in listOf(1f,2f)) {
                for (locale in WeaveLanguage.entries) for (page in QuickStartStep.entries) {
                    compose.runOnIdle { palette.value=theme;width.value=widthDp;scale.value=fontScale;language.value=locale;step.value=page }
                    val button=primary().performScrollTo().assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
                    val surface=compose.onNodeWithTag("quick-start").fetchSemanticsNode()
                    assertTrue("Primary clipped at $theme/$widthDp/$fontScale/$locale/$page",button.boundsInRoot.left>=surface.boundsInRoot.left && button.boundsInRoot.right<=surface.boundsInRoot.right)
                    assertTrue("Touch target below 48dp at $theme/$widthDp/$fontScale/$locale/$page: size=${button.size}, density=$activeDensity",button.size.height / activeDensity >= 48f)
                }
            }
        }
    }
}
