package io.weave.client.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.diagnostics.ConnectionDiagnosis
import io.weave.client.core.diagnostics.DiagnosisStep
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticsHomeUiTest {
    @get:Rule val compose = createComposeRule()
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val zh = base.createConfigurationContext(android.content.res.Configuration(base.resources.configuration).apply {
        setLocale(java.util.Locale.SIMPLIFIED_CHINESE)
    }).resources

    private val ok = DiagnosisStep(DiagnosisStep.State.OK, 20)
    private fun result(node: DiagnosisStep = ok, target: DiagnosisStep = ok) =
        ConnectionDiagnosis(true, ok, "Match", listOf("NODE"), ConnectionDiagnosis.Exit.PROXY, node, target, !target.failed)

    private fun show(glance: DiagnosticsGlance, connect: () -> Unit = {}, details: (Boolean) -> Unit = {}, check: suspend () -> ConnectionDiagnosis) =
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE, LocalResources provides zh) {
                WeaveTheme {
                    SettingsScreen(NetworkPreferences(), WeaveLanguage.SIMPLIFIED_CHINESE, DnsProbeState(), PaddingValues(0.dp),
                        onOpenVpnSettings = {}, onAutomaticStrategySelected = {}, onStrategyScopeSelected = {},
                        onDnsTransportSelected = {}, onDnsProfileSelected = {}, onDnsRoutingModeSelected = {},
                        onCustomDnsEndpointSaved = { _, done -> done(null) }, onProbeDnsProviders = {}, onIpv6ModeSelected = {},
                        onBlockUdpStunChanged = {}, onDomesticDirectChanged = {}, onPaletteSelected = {},
                        onLanguageSelected = {}, onShowVpnDisclosure = {}, onOpenPrivacyObservatory = {},
                        onOpenRecoveryCenter = {}, onOpenPolicyPacks = {}, onOpenLocalRouteRules = {},
                        onOpenRecords = details, diagnosticsGlance = { glance }, onConnect = connect, onCheckPath = check,
                        ruleCounts = { RuleCounts(rules = 3) })
                }
            }
        }

    private fun verdict() {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("path-verdict").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun stretchesStayOnTheCircleCentersWhenLabelsWrap() {
        val width = mutableStateOf(320)
        val scale = mutableStateOf(1f)
        compose.setContent {
            FixtureShell(fontScale = scale.value) {
                CompositionLocalProvider(LocalResources provides zh) {
                    DiagnosisPathCard(true, { error("unexpected probe") }, {},
                        Modifier.requiredWidth(width.value.dp).padding(horizontal = WeaveUiTokens.screenHorizontal))
                }
            }
        }
        for (w in listOf(320, 640)) for (s in listOf(1f, 1.5f)) {
            compose.runOnIdle { width.value = w; scale.value = s }
            val stop = compose.onNodeWithTag("path-exit").fetchSemanticsNode().boundsInRoot
            val center = stop.top + with(compose.density) { 4.dp.roundToPx() + STOP_SIZE.roundToPx() / 2f }
            for (tag in listOf("path-node", "path-target")) {
                val line = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                assertEquals("$tag at $w dp, $s", center, line.center.y, 1f)
            }
        }
    }

    @Test fun aTapWalksThePathAndNamesTheBrokenStretch() {
        var checks = 0
        val opened = mutableListOf<Boolean>()
        show(DiagnosticsGlance(true, 12, true, 42, "5/5"), details = { opened += it }) {
            checks++
            if (checks == 1) result() else result(DiagnosisStep(DiagnosisStep.State.FAILED, 6_000, FailureReason.TIMEOUT),
                DiagnosisStep(DiagnosisStep.State.FAILED, 6_000, FailureReason.TIMEOUT))
        }
        compose.onNodeWithTag("settings-jump-diagnostics").performScrollTo().performClick()
        listOf("12", "42 ms", "5/5", "已开启").forEach { compose.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        compose.onNodeWithText(zh.getString(R.string.diag_title)).assertDoesNotExist()
        // Nothing is contacted before the tap.
        compose.runOnIdle { assertEquals(0, checks) }
        compose.onNodeWithTag("path-target").performScrollTo().performClick()
        verdict()
        compose.onNodeWithTag("path-verdict").assertTextEquals(zh.getString(R.string.diag_ok_verdict))
        compose.onNodeWithTag("path-node").performClick()
        compose.waitUntil(5_000) { checks == 2 }
        verdict()
        compose.onNodeWithTag("path-verdict").assertTextEquals(zh.getString(R.string.diag_v_node))
        compose.onNodeWithTag("path-site").performClick()
        compose.runOnIdle { assertEquals(listOf(true), opened) }
        compose.onNodeWithTag("settings-jump-routing").performScrollTo().performClick()
        compose.onNodeWithText("3").assertIsDisplayed()
    }

    @Test fun withoutAConnectionTheTapConnectsInsteadOfChecking() {
        var checks = 0
        var connects = 0
        show(DiagnosticsGlance(), connect = { connects++ }) { checks++; result() }
        compose.onNodeWithTag("settings-jump-diagnostics").performScrollTo().performClick()
        compose.onNodeWithTag("path-node").performClick()
        compose.runOnIdle { assertEquals(0 to 1, checks to connects) }
    }

    @Test fun toolsThatNeedAConnectionOfferIt() {
        var connects = 0
        val offered = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE, LocalResources provides zh,
                LocalConnectAction provides if (offered.value) ({ connects++; Unit }) else null) {
                WeaveTheme {
                    CompositionLocalProvider(LocalOfflineBar provides { connect ->
                        OfflineBar(io.weave.client.domain.DashboardState(), connect, {}, {})
                    }) { NeedsConnection() }
                }
            }
        }
        compose.onNodeWithText("未连接").assertIsDisplayed()
        compose.onNodeWithContentDescription("连接").performClick()
        compose.runOnIdle { assertEquals(1, connects); offered.value = false }
        compose.onNodeWithContentDescription("连接").assertDoesNotExist()
    }
}
