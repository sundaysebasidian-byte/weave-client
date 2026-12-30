package io.weave.client.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.diagnostics.*
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RetainedConfiguration
import io.weave.client.domain.RoutingMode
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic reports only. Does not start VPN, contact endpoints or write the clipboard. */
@RunWith(AndroidJUnit4::class)
class DiagnosticSummaryUiTest {
    @get:Rule val compose = createComposeRule()
    private var localReport by mutableStateOf(PrivacyObservationReport(1, emptyList()))
    private var extraProgress by mutableStateOf(emptyList<CommonEndpointResult>())

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureUi") != "true") return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        java.io.File(instrumentation.targetContext.cacheDir, name).outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    private fun show(
        running: Boolean,
        dns: PrivacyDnsState = PrivacyDnsState(),
        leaks: LeakProbeState = LeakProbeState(),
        browser: BrowserPrivacyResult? = null,
        onRunDnsCheck: (() -> Unit)? = null,
        clipboardService: (() -> Any?)? = null,
    ) {
        val row = CommonEndpointResult(CommonEndpointProbe.COMMON_ENDPOINTS.first(),
            CommonEndpointState.ATTENTION, null, null, "域名解析失败", EndpointFailure.DNS)
        compose.setContent {
            var checking by remember { mutableStateOf(running) }
            val currentContext = LocalContext.current
            val context = remember(currentContext, clipboardService) {
                if (clipboardService == null) currentContext else object : ContextWrapper(currentContext) {
                    override fun getSystemService(name: String): Any? =
                        if (name == Context.CLIPBOARD_SERVICE) clipboardService() else super.getSystemService(name)
                }
            }
            CompositionLocalProvider(LocalContext provides context) {
                WeaveTheme {
                    NetworkPrivacyCenterDialog(
                        dns = dns,
                        report = localReport,
                        ipQualityState = IpQualityProbeState(),
                        endpointState = CommonEndpointProbeState(running = checking,
                            report = if (checking) null else CommonEndpointReport(1, listOf(row), 10),
                            progress = if (checking) listOf(row) + extraProgress else emptyList()),
                        browserResult = browser, browserProbeRequest = null, browserError = null,
                        onRunFullCheck = { checking = true }, onCancel = { checking = false },
                        onRunBrowserCheck = {}, onBrowserResult = {}, onBrowserError = {},
                        onRunDnsCheck = onRunDnsCheck,
                        leaks = leaks,
                        canCreateBrowserProbe = { false }, browserCheckEnabled = false,
                        onOpenVpnSettings = {}, downloadState = DownloadProbeState(), onDownloadProbe = {}, onDismiss = {},
                    )
                }
            }
        }
    }

    private fun openTab(tab: String) {
        val tag = "diagnostic-$tab"
        compose.onNodeWithTag("diagnostic-tabs").performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
    }

    @Test fun localReportUpdatesRetainedConfigurationAndLockdownInPlace() {
        val config = PrivacyConfiguration.from(RoutingMode.DIRECT, NetworkPreferences(), emptyList(), null)
        val runtime = VpnRuntimeSnapshot(
            state = ConnectionState.CONNECTED, pathStatus = NetworkPathStatus.TUN_READY,
            installedTunIpMode = config.ipv6Mode, installedPrivacy = config,
            retainedConfiguration = RetainedConfiguration(RoutingMode.DIRECT, "Fixture rejection"),
        )
        localReport = PrivacyObservatory.inspectSession(runtime, false) { error("Unexpected saved settings") }
        show(running = false)
        openTab("LOCAL")
        val list = compose.onNodeWithTag("network-privacy-list")
        fun reveal(text: String) {
            list.performScrollToNode(hasText(text))
            compose.onNodeWithText(text).assertIsDisplayed()
        }
        reveal("新配置未生效")
        reveal("Fixture rejection")
        capture("privacy-retained.png")
        reveal(DirectExposure.ALL.detail)
        reveal("系统断网保护尚未开启；请在系统 VPN 设置中开启")
        compose.runOnIdle {
            localReport = PrivacyObservatory.inspectSession(runtime.copy(retainedConfiguration = null), true) {
                error("Unexpected saved settings")
            }
        }
        reveal("系统已确认始终开启 VPN 和阻止无 VPN 连接")
        reveal("本地运行状态确认 TUN 已建立")
        compose.onNodeWithText("Fixture rejection").assertDoesNotExist()
    }

    @Test fun browserProbeWithNoCandidatesDisplaysUnknownAndRetainsScope() {
        show(
            running = false,
            browser = BrowserPrivacyResult(
                userAgent = "Synthetic UA", platform = "", languages = "", timezone = "", screen = "",
                hardware = "", clientHints = "", privacySignals = "", canvasHash = "", webGl = "",
                webrtcSupported = true, candidates = emptyList(), error = null,
            ),
        )
        openTab("BROWSER")
        val scope = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(io.weave.client.R.string.privacy_view_scope)
        compose.onNodeWithText(scope).assertIsDisplayed()
        compose.onNodeWithText("未知").assertIsDisplayed()
        compose.onNodeWithText("0 ICE").assertDoesNotExist()
        capture("privacy-browser-no-candidates.png")
    }

    @Test fun firstDnsCheckLabelsAndRunsOnlyThatSection() {
        var dnsRuns = 0
        show(running = false, onRunDnsCheck = { dnsRuns++ })
        openTab("DNS")
        val label = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(io.weave.client.R.string.privacy_run_section)
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasText(label))
        compose.onNodeWithText(label).assertIsEnabled().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(1, dnsRuns) }
    }

    @Test fun browserCheckIsDisabledWithoutAnEligibleTunnel() {
        show(false)
        openTab("BROWSER")
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasTestTag("diagnostic-run-browser"))
        compose.onNodeWithTag("diagnostic-run-browser").assertIsNotEnabled()
    }

    @Test fun browserProbeRetiresCanceledCallbacksAndAllowsRetryAfterSameRevisionPathLoss() {
        val revision = 42L
        val noPath = "网络尚未就绪，请连接并等待恢复后重试"
        val session = BrowserProbeSession()
        var pathAvailable = true
        var dialogVisible by mutableStateOf(true)
        val callbacks = mutableListOf<Pair<(BrowserPrivacyResult) -> Unit, (String) -> Unit>>()
        val syntheticResult = BrowserPrivacyResult(
            userAgent = "Synthetic lifecycle UA", platform = "", languages = "", timezone = "", screen = "",
            hardware = "", clientHints = "", privacySignals = "", canvasHash = "", webGl = "",
            webrtcSupported = true, candidates = emptyList(), error = null,
        )
        compose.setContent {
            val request = session.request
            WeaveTheme {
                if (dialogVisible) NetworkPrivacyCenterDialog(
                    report = PrivacyObservationReport(1, emptyList()),
                    ipQualityState = IpQualityProbeState(), endpointState = CommonEndpointProbeState(),
                    browserResult = session.result, browserProbeRequest = request, browserError = session.error,
                    onRunFullCheck = {}, onRunBrowserCheck = { session.start(pathAvailable, noPath) },
                    onBrowserResult = {
                        session.finish(request, revision, revision, { pathAvailable }, noPath, result = it)
                    },
                    onBrowserError = {
                        session.finish(request, revision, revision, { pathAvailable }, noPath, error = it)
                    },
                    canCreateBrowserProbe = { pathAvailable }, browserCheckEnabled = true,
                    onOpenVpnSettings = {}, downloadState = DownloadProbeState(), onDownloadProbe = {},
                    onCancel = session::cancelPending, onDismiss = { dialogVisible = false; session.clear() },
                    renderBrowserProbe = { _, _, onResult, onError ->
                        androidx.compose.runtime.DisposableEffect(Unit) {
                            callbacks += onResult to onError
                            onDispose {}
                        }
                    },
                )
            }
        }
        fun runBrowserCheck() {
            compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasTestTag("diagnostic-run-browser"))
            compose.onNodeWithTag("diagnostic-run-browser").assertIsEnabled().performClick()
        }
        openTab("BROWSER")
        runBrowserCheck()
        compose.onNodeWithTag("diagnostic-dismiss-or-cancel").performClick()
        runBrowserCheck()
        compose.runOnIdle {
            org.junit.Assert.assertEquals(2, callbacks.size)
            val pending = requireNotNull(session.request)
            callbacks[0].first(syntheticResult)
            callbacks[0].second("old renderer error")
            org.junit.Assert.assertSame(pending, session.request)
            org.junit.Assert.assertNull(session.result)
            org.junit.Assert.assertNull(session.error)
            pathAvailable = false
            callbacks[1].first(syntheticResult)
            org.junit.Assert.assertNull(session.request)
            org.junit.Assert.assertNull(session.result)
            org.junit.Assert.assertEquals(noPath, session.error)
            pathAvailable = true
        }
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasTestTag("diagnostic-retry-browser"))
        compose.onNodeWithTag("diagnostic-retry-browser").assertIsEnabled().performClick()
        compose.runOnIdle {
            org.junit.Assert.assertEquals(3, callbacks.size)
            callbacks[2].first(syntheticResult)
            session.cancelPending()
            org.junit.Assert.assertEquals(syntheticResult, session.result)
            org.junit.Assert.assertNull(session.request)
            org.junit.Assert.assertNull(session.error)
        }
        compose.onNodeWithTag("diagnostic-dismiss-or-cancel").assertDoesNotExist()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.waitUntil(5_000) { !dialogVisible }
        compose.onNodeWithTag("diagnostic-tabs").assertDoesNotExist()
        compose.runOnIdle {
            callbacks[2].second("late error after dismiss")
            org.junit.Assert.assertNull(session.result)
            org.junit.Assert.assertNull(session.error)
        }
    }

    @Test fun overviewArcAndLabelSelectOneCardAndOpenTheOriginalDetail() {
        show(false, PrivacyDnsState(path = CoreApi.DnsPath(41, true, emptyList())))
        val list = compose.onNodeWithTag("network-privacy-list")
        val ring = compose.onNodeWithTag("evidence-ring")
        for (tag in listOf("diagnostic-start", "diagnostic-dismiss-or-cancel")) {
            val action = compose.onNodeWithTag(tag)
            compose.waitUntil(5_000) { action.isDisplayed() }
            action.performClick()
        }
        compose.waitUntil(5_000) { compose.onNodeWithTag("diagnostic-start").isDisplayed() }
        compose.waitUntil(5_000) { ring.isDisplayed() }
        compose.onNodeWithTag("evidence-SITES").assertIsSelected()
        ring.performTouchInput {
            click(androidx.compose.ui.geometry.Offset(center.x - height * 0.26f, center.y - height * 0.36f))
        }
        val dns = compose.onNodeWithTag("evidence-DNS")
        dns.assertIsSelected()
        compose.onNodeWithTag("evidence-SITES").assertIsDisplayed().performClick().assertIsSelected()
        dns.assertIsDisplayed().performClick()
        list.performScrollToNode(hasTestTag("evidence-detail"))
        val card = compose.onNodeWithTag("evidence-detail")
        compose.waitUntil(5_000) { card.isDisplayed() }
        card.assert(hasText("41 ms")).performClick()
        compose.waitUntil(5_000) { compose.onNodeWithTag("diagnostic-DNS").isDisplayed() }
        compose.onNodeWithTag("diagnostic-DNS").assertIsSelected()
        compose.onNodeWithText("example.com · 41 ms", substring = true).assertIsDisplayed()
    }

    @Test fun nativeDnsPageShowsObservedAnswerAndKeepsResolverAddressPrivate() {
        show(false, PrivacyDnsState(path = CoreApi.DnsPath(41, true, listOf(
            CoreApi.DnsAttempt("private.example", "DoH", 39, "answered", true),
        ))))
        openTab("DNS")
        compose.onNodeWithText("example.com · 41 ms", substring = true).assertIsDisplayed()
        compose.onNodeWithText("DoH · 39 ms", substring = true).assertIsDisplayed()
        compose.onNodeWithText("private.example", substring = true).assertDoesNotExist()
    }

    @Test fun leakTestShowsLeaksFirstAndReplacesTheSettingsItMeasured() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        localReport = PrivacyObservatory.inspect(ConnectionState.CONNECTED, RoutingMode.RULE, NetworkPreferences())
        val measured = LeakReport.of(LeakEvidence(
            ipv4 = LeakPath.TUNNEL, ipv6 = LeakPath.NONE, exits = setOf("203.0.113.7"), own = setOf("198.51.100.20"),
            plainDnsAnswered = true, resolver = listOf("192.0.2.99", "edns0-client-subnet 198.51.100.0/24"), dotOpen = false,
            stun = null, addedCertificates = listOf("Fixture authority"),
        ))
        show(running = false, leaks = LeakProbeState(report = measured))
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasTestTag("evidence-detail"))
        compose.onNodeWithText(app.getString(io.weave.client.R.string.leak_count, 1)).assertIsDisplayed()
        openTab("LOCAL")
        val list = compose.onNodeWithTag("network-privacy-list")
        compose.onNodeWithText("198.51.100.0/24").assertIsDisplayed()
        capture("privacy-leaks.png")
        for (finding in measured.results.map { it.finding }) {
            val text = app.getString(leakText(finding))
            list.performScrollToNode(hasText(text))
            compose.onNodeWithText(text).assertIsDisplayed()
        }
        val measuredSetting = localReport.observations.single { it.id == "dns-leak-guard" }.title
        val otherSetting = localReport.observations.single { it.id == "kill-switch" }.title
        list.performScrollToNode(hasText(otherSetting))
        compose.onNodeWithText(measuredSetting).assertDoesNotExist()
    }

    @Test fun unavailableDnsDoesNotShowAnAnswerFromAnEarlierRun() {
        show(false, PrivacyDnsState(failure = PrivacyDnsFailure.NO_TUNNEL))
        openTab("DNS")
        compose.onNodeWithText("网络尚未就绪，请连接并等待恢复后重试").assertIsDisplayed()
        compose.onNodeWithText("DNS 应答已验证", substring = true).assertDoesNotExist()
    }

    @Test fun failedResolverQueryDoesNotMisreportTheTunnelAsDisconnected() {
        show(false, PrivacyDnsState(failure = PrivacyDnsFailure.QUERY_FAILED))
        openTab("DNS")
        compose.onNodeWithText("请求失败").assertIsDisplayed()
        compose.onNodeWithText("网络尚未就绪，请连接并等待恢复后重试").assertDoesNotExist()
    }

    @Test fun completedEvidenceCanBePreviewedWithoutSendingOrCopying() {
        show(false)
        compose.waitForIdle()
        capture("weave-diagnostics-overview.png")
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasText("预览脱敏摘要"))
        compose.onNodeWithText("预览脱敏摘要").performClick()
        compose.onNodeWithText("脱敏检测摘要").assertIsDisplayed()
        compose.onNodeWithText("复制").assertIsDisplayed()
        capture("weave-diagnostics-summary.png")
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("脱敏检测摘要").assertDoesNotExist()
    }

    @Test fun safeSummaryPreviewExplainsLocalEvidenceWithoutPrivateDetails() {
        localReport = PrivacyObservationReport(1, listOf(
            PrivacyObservation("vpn", "PRIVATE_VPN_TITLE", ObservatoryState.VERIFIED, "PRIVATE_VPN_DETAIL"),
            PrivacyObservation("dns", "PRIVATE_DNS_TITLE", ObservatoryState.CONFIGURED, "PRIVATE_DNS_DETAIL"),
            PrivacyObservation("direct", "PRIVATE_DIRECT_TITLE", ObservatoryState.UNKNOWN, "PRIVATE_DIRECT_DETAIL"),
        ))
        show(false)
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasText("预览脱敏摘要"))
        compose.onNodeWithText("预览脱敏摘要").performClick()
        compose.onNodeWithText("脱敏检测摘要").assertIsDisplayed()
        listOf("local.vpn=VERIFIED", "local.dns=CONFIGURED", "local.direct=UNKNOWN",
            "local.kill-switch=ABSENT").forEach { value ->
            compose.onNodeWithText(value, substring = true).assertExists()
        }
        compose.onNodeWithText("local.vpn=VERIFIED", substring = true)
            .assert(hasText("PRIVATE_VPN_TITLE", substring = true).not())
            .assert(hasText("PRIVATE_DNS_DETAIL", substring = true).not())
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("脱敏检测摘要").assertDoesNotExist()
    }

    @Test fun deniedClipboardLeavesDiagnosticPreviewOpenForRetry() {
        var attempts = 0
        show(false, clipboardService = {
            attempts++
            throw SecurityException("Managed profile denies clipboard access")
        })
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasText("预览脱敏摘要"))
        compose.onNodeWithText("预览脱敏摘要").performClick()
        repeat(2) {
            compose.onNodeWithText("脱敏检测摘要").assertIsDisplayed()
            compose.onNodeWithText("复制").performClick()
        }
        compose.onNodeWithText("脱敏检测摘要").assertIsDisplayed()
        compose.onNodeWithText("已复制脱敏摘要").assertDoesNotExist()
        compose.runOnIdle { org.junit.Assert.assertEquals(2, attempts) }
    }

    @Test fun runningEvidenceCannotBeCopiedAndShowsIndividualFailure() {
        show(true)
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasText("预览脱敏摘要"))
        compose.onNodeWithText("预览脱敏摘要").assertIsNotEnabled()
        openTab("SITES")
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasText("域名解析失败"))
        compose.onNodeWithText("域名解析失败").assertIsDisplayed()
        capture("weave-diagnostics-progress.png")
    }

    @Test fun completedRowsDoNotMoveOtherEndpointSlots() {
        show(true)
        openTab("SITES")
        compose.onNodeWithTag("network-privacy-list").performScrollToNode(hasText("YouTube"))
        val before = compose.onNodeWithText("YouTube").fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle {
            val endpoint = CommonEndpointProbe.COMMON_ENDPOINTS.first { it.id == "tiktok" }
            extraProgress = listOf(CommonEndpointResult(endpoint, CommonEndpointState.VERIFIED, 20, 204, ""))
        }
        compose.waitForIdle()
        val after = compose.onNodeWithText("YouTube").fetchSemanticsNode().boundsInRoot.top
        org.junit.Assert.assertEquals("Completing a prior row must not shift the selected slot", before, after, 1f)
    }
}
