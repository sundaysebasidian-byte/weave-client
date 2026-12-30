package io.weave.client.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.diagnostics.*
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MeasureUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences = context.getSharedPreferences("measure_servers_v1", 0)
    private val nodes = listOf("Fixture A", "Fixture B").mapIndexed { index, name ->
        ProxyNode("n$index", name, "", "fixture", "http", null)
    }

    @Before @After fun forgetServers() { preferences.edit().clear().commit() }

    private class Fixture : MeasureSource {
        val calls = CopyOnWriteArrayList<String>()
        val loads = CopyOnWriteArrayList<String>()
        var onLoad: suspend () -> Unit = {}
        var hold = false
        var waitForUpload: CompletableDeferred<Unit>? = null
        val stopped = CompletableDeferred<Unit>()
        var problems = emptyList<TlsReport.Problem>()

        override suspend fun load(lines: List<MeasureLine>) {
            lines.filter { it.kind == MeasureLine.Kind.NODE }.takeIf { it.isNotEmpty() }?.let { nodes -> loads += nodes.joinToString { it.node } }
            onLoad()
        }
        override suspend fun latency(line: MeasureLine, target: DiagnosisTarget, samples: Int): LatencyReport {
            calls += "latency ${line.kind} ${line.node} ${target.host}"
            if (hold) try { awaitCancellation() } finally { stopped.complete(Unit) }
            if (line.node == "Fixture B") throw MeasureFailure(FailureReason.LINE)
            val time = if (line.kind == MeasureLine.Kind.DIRECT) 210L else 45L
            return LatencyReport(listOf(line.node), List(samples) { LatencySample(90, time + it % 2, null) })
        }
        override suspend fun speed(line: MeasureLine, url: String, upload: Boolean, bytes: Long): SpeedReport {
            calls += "speed $upload $bytes $url"
            if (upload) {
                val paused = waitForUpload ?: throw MeasureFailure(FailureReason.STATUS)
                paused.await()
                return SpeedReport(listOf("DIRECT"), 12.0, bytes, 7_000)
            }
            return SpeedReport(listOf("weave:abcdefgh:Fixture A", "Auto"), 88.4, bytes, 5_000)
        }
        override suspend fun entry(line: MeasureLine, service: String): Long? {
            calls += "entry ${line.node} $service"
            return if (line.node == "Fixture A") 123L else null
        }
        override suspend fun udp(line: MeasureLine, stun: List<String>, quic: String): UdpReport {
            calls += "udp ${stun.joinToString()}"
            return UdpReport(listOf("DIRECT"), true, DiagnosisStep(DiagnosisStep.State.OK, 20), DiagnosisStep(DiagnosisStep.State.OK, 60),
                "192.0.2.77:40000", UdpReport.Nat.SYMMETRIC)
        }
        override suspend fun tls(line: MeasureLine, target: DiagnosisTarget): TlsReport {
            calls += "tls ${target.host}:${target.port}"
            return TlsReport(listOf("DIRECT"), "TLS 1.3", "TLS_AES_128_GCM_SHA256", "h2", 90, problems, "Fixture Root",
                listOf(CertificateInfo("site.fixture", "Fixture CA", 0, 4_102_444_800_000, listOf("site.fixture"), 3, "ECDSA P-256",
                    "ECDSA-SHA256", "ab".repeat(32))))
        }
        override suspend fun trace(node: MeasureLine?, host: String): TraceReport {
            calls += "trace ${node?.node} $host"
            return TraceReport("192.0.2.9", false, listOf(TraceHop(1, "192.0.2.1", listOf(1.2, 1.4), 3), TraceHop(2, "", emptyList(), 3)))
        }
        override suspend fun mtu(node: MeasureLine?, host: String): MtuReport {
            calls += "mtu ${node?.node} $host"
            return MtuReport("192.0.2.9", 1500, 1400, false)
        }
    }

    private fun show(source: Fixture, session: () -> Long = { 1L }, connected: Boolean = true) = compose.setContent {
        CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
            WeaveTheme { StillKeyboard { MeasureScreen(source, nodes, connected, session(), onDismiss = {}) } }
        }
    }

    private fun tap(tag: String) {
        waitForTag(tag)
        val target = compose.onNodeWithTag(tag)
        if (tag !in setOf("measure-run", "measure-options", "measure-parameter", "measure-confirm", "node-metered-confirm")) {
            target.performScrollTo()
        }
        compose.waitUntil(5_000) { target.isDisplayed() }
        target.assertIsEnabled().performClick()
    }

    private fun open(tool: String) = tap("measure-$tool")
    private fun run() = tap("measure-run")
    private fun parameters() = tap("measure-options")
    private fun confirm() = tap("measure-confirm")
    private fun waitForTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitFor(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun selectTwo() {
        compose.onNodeWithTag("line-add").performScrollTo().performClick()
        waitFor("Fixture B")
        compose.onNodeWithText("Fixture A").performClick()
        compose.onNodeWithText("Fixture B").performClick()
        compose.onNodeWithTag("measure-nodes-done").performClick()
    }

    @Test fun allSevenCardsOpenTheMatchingToolWithoutStartingAProbeAtLargeFontInRtl() {
        val source = Fixture()
        var current by mutableStateOf(MeasureTool.COMPARE)
        compose.setContent {
            WeaveTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f),
                    LocalLayoutDirection provides LayoutDirection.Rtl) {
                    androidx.compose.runtime.key(current) {
                        MeasureScreen(source, nodes, true, 1L, onDismiss = {})
                    }
                }
            }
        }
        for (tool in MeasureTool.entries) {
            compose.runOnIdle { current = tool }
            open(tool.name.lowercase())
            waitForTag("measure-run")
            val heading = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Heading)
            val title = when (tool) {
                MeasureTool.SPEED -> R.string.plot_speed
                MeasureTool.PATH -> R.string.plot_trace
                MeasureTool.TLS -> R.string.plot_tls
                MeasureTool.BATCH -> R.string.plot_batch
                MeasureTool.ENTRIES -> R.string.plot_entries
                else -> tool.title
            }
            compose.onNode(hasText(context.getString(title)) and heading).assertIsDisplayed()
            for (id in listOf("measure-options", "measure-parameter", "measure-run")) {
                compose.onNodeWithTag(id).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            }
            tap("measure-parameter")
            waitForTag("measure-inputs")
            assertTrue(source.calls.isEmpty() && source.loads.isEmpty())
        }
    }

    @Test fun uploadInProgressKeepsTheActualDownloadAndStopsOnTheFinalValue() {
        val gate = CompletableDeferred<Unit>()
        val source = Fixture().apply { waitForUpload = gate }
        show(source)
        open("speed")
        run()
        waitForTag("speed-active")
        waitFor("88.4")
        waitFor(context.getString(R.string.mt_down) + " Mbps")
        gate.complete(Unit)
        waitFor("12")
        waitFor(context.getString(R.string.mt_up) + " Mbps")
        compose.onNodeWithTag("speed-active").assertDoesNotExist()
        compose.onNodeWithText("88.4").assertExists()
        assertEquals(2, source.calls.size)
    }

    @Test fun meteredBatchRequiresConsentAndDividesTheLimit() {
        val source = Fixture()
        compose.setContent { WeaveTheme { NodeBatchScreen(source, nodes, true, {}, metered = { true }) } }
        run()
        compose.onNodeWithTag("measure-confirm").assertIsNotEnabled()
        selectTwo()
        confirm()
        waitForTag("node-metered-confirm")
        assertTrue(source.calls.isEmpty() && source.loads.isEmpty())
        compose.onNodeWithTag("node-metered-confirm").performClick()
        compose.waitUntil(5_000) { source.calls.size == 2 }
        assertEquals(List(2) { "speed false 5000000 ${MeasureEndpoints.DOWNLOAD}" }, source.calls.toList())
    }

    @Test fun entryMatrixContainsOnlyMeasuredTimesAndGaps() {
        val source = Fixture()
        show(source)
        open("entries")
        parameters()
        selectTwo()
        assertTrue(source.calls.isEmpty())
        confirm()
        waitForTag("node-matrix")
        compose.waitUntil(5_000) { source.calls.size == 6 }
        compose.waitForIdle()
        for ((column, site) in entrySites.withIndex()) {
            val measured = compose.onNodeWithTag("entry-0-$column")
            measured.assert(hasContentDescription("Fixture A, ${site.label}, 123 ms"))
            val gap = compose.onNodeWithTag("entry-1-$column")
            gap.assert(hasContentDescription("Fixture B, ${site.label}, " + context.getString(R.string.mt_silent)))
            tap("entry-0-$column")
            measured.assertIsSelected()
            compose.onNodeWithText("123 ms").performScrollTo().assertIsDisplayed()
            tap("entry-1-$column")
            gap.assertIsSelected()
            compose.onNodeWithText(context.getString(R.string.mt_silent)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("123 ms").assertDoesNotExist()
        }
    }

    @Test fun shareWaitsForConsentAndExplainsLossyExports() {
        var reads = 0
        compose.setContent { WeaveTheme { NodeShareSheet({ reads++; null }) {} } }
        compose.onNodeWithTag("node-link").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, reads) }
        compose.onNodeWithTag("node-reveal").performClick()
        waitFor(context.getString(R.string.node_lossy))
        compose.runOnIdle { assertEquals(1, reads) }
        compose.onNodeWithTag("node-link").assertDoesNotExist()
    }

    @Test fun nothingIsAvailableWithoutAConnection() {
        show(Fixture(), connected = false)
        waitFor(context.getString(R.string.sp_offline))
        compose.onNodeWithTag("measure-compare").assertDoesNotExist()
    }

    @Test fun comparisonRunsOnlyAfterATapAndRanksLines() {
        val source = Fixture()
        show(source)
        open("compare")
        parameters()
        compose.onNodeWithTag("line-add").performScrollTo().performClick()
        waitFor("Fixture B")
        compose.onNodeWithText("Fixture A").performClick()
        compose.onNodeWithText("Fixture B").performClick()
        compose.onNodeWithTag("measure-nodes-done").performClick()
        compose.waitForIdle()
        assertTrue(source.calls.isEmpty())
        confirm()
        waitFor(context.getString(R.string.mt_line_missing))
        val rows = compose.onAllNodesWithTag("compare-row")
        assertEquals(3, rows.fetchSemanticsNodes().size)
        rows[0].assert(hasText("Fixture A")).assert(hasContentDescription("45 ms", substring = true))
        rows[2].assert(hasText("Fixture B")).assert(hasText(context.getString(R.string.mt_line_missing)))
        assertEquals(3, source.calls.size)
        assertEquals("the chosen nodes load together, once", listOf("Fixture A, Fixture B"), source.loads.toList())
        assertTrue(source.calls.all { it.endsWith(MeasureEndpoints.LATENCY_HOST) })
    }

    @Test fun leavingARunningMeasurementCancelsIt() {
        val source = Fixture().apply { hold = true }
        val session = mutableStateOf(1L)
        show(source, session = { session.value })
        open("compare")
        run()
        compose.waitUntil(5_000) { source.calls.isNotEmpty() }
        compose.waitForIdle()
        compose.onNodeWithTag("compare-row").assertExists()
        compose.onNodeWithTag("measure-run").assert(hasContentDescription(localizeWeaveText("取消", WeaveLanguage.SIMPLIFIED_CHINESE)))
        session.value = 2L
        compose.waitUntil(5_000) { source.stopped.isCompleted }
        compose.onAllNodesWithTag("compare-row").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test fun loadingANodeKeepsTheOpenToolAcrossTheReconnect() {
        val session = MeasureSession()
        var runtime by mutableStateOf(VpnRuntimeSnapshot(ConnectionState.CONNECTED, revision = 4))
        val source = Fixture()
        source.onLoad = {
            session.keep({ runtime }) {
                runtime = VpnRuntimeSnapshot(ConnectionState.CONNECTING, revision = 5)
                delay(300)
                runtime = VpnRuntimeSnapshot(ConnectionState.CONNECTED, revision = 6)
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme { MeasureScreen(source, nodes, session.connected(runtime), session.of(runtime), onDismiss = {}) }
            }
        }
        open("udp")
        parameters()
        compose.onNodeWithTag("line-node").performScrollTo().performClick()
        waitFor("Fixture A")
        compose.onNodeWithText("Fixture A").performClick()
        confirm()
        waitForTag("udp-result")
        compose.onNodeWithText("Fixture A").assertExists()
        assertEquals(listOf("Fixture A"), source.loads.toList())
        // Any later reconnect still discards the results.
        runtime = VpnRuntimeSnapshot(ConnectionState.CONNECTED, revision = 8)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("udp-result").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun ownSpeedServersReplaceTheDefaultOnes() {
        val source = Fixture()
        show(source)
        open("speed")
        parameters()
        compose.onNodeWithTag("speed-custom").performScrollTo().performClick()
        compose.onNodeWithTag("measure-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("speed-upload-url").performTextReplacement("not an address")
        compose.onNodeWithTag("measure-confirm").assertIsNotEnabled()
        for (url in listOf("https://up.fixture:0/", "https://up.fixture:65536/", "https://up.fixture:/")) {
            compose.onNodeWithTag("speed-upload-url").performTextReplacement(url)
            compose.onNodeWithTag("measure-confirm").assertIsNotEnabled()
        }
        compose.onNodeWithTag("speed-upload-url").performTextReplacement("https://up.fixture/")
        compose.onNodeWithTag("speed-download-url").performTextReplacement("https://down.fixture/file")
        compose.onNodeWithTag("measure-confirm").assertIsEnabled()
        confirm()
        waitFor("88.4")
        waitFor(context.getString(R.string.mt_down) + " Mbps")
        waitFor(context.getString(R.string.mt_status))
        assertEquals(listOf("speed false 10000000 https://down.fixture/file", "speed true 10000000 https://up.fixture/"), source.calls.toList())
        // The core's private node prefix never reaches the screen.
        compose.onNodeWithText("weave:", substring = true).assertDoesNotExist()
    }

    @Test fun ownStunServerIsTheOnlyOneContacted() {
        val source = Fixture()
        show(source)
        open("udp")
        parameters()
        compose.onNodeWithTag("stun-custom").performScrollTo().performClick()
        compose.onNodeWithTag("stun-address").performTextReplacement("stun.fixture")
        confirm()
        waitForTag("udp-result")
        compose.onNodeWithText("192.0.2.77:40000").performScrollTo()
        compose.onNodeWithText(context.getString(R.string.mt_nat_symmetric)).performScrollTo()
        assertEquals(listOf("udp stun.fixture:3478"), source.calls.toList())
    }

    @Test fun onlyAnEmptyTargetTakesTheKeyboardWhenParametersOpen() {
        val source = Fixture()
        show(source)
        open("tls")
        // A secure sheet need not expose a stable accessibility window ID. These are
        // the actual Android views backing the app's Compose semantics roots.
        fun ownerView(tag: String): android.view.View? =
            (compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
                .singleOrNull()?.root as? ViewRootForTest)?.view
        fun awaitFocusedOwner(tag: String, excluded: Set<android.view.View> = emptySet()): android.view.View {
            var focused: android.view.View? = null
            compose.waitUntil(10_000) {
                val candidate = ownerView(tag)
                if (candidate == null || candidate in excluded) false
                else compose.runOnIdle {
                    if (candidate.isAttachedToWindow && candidate.hasWindowFocus() && candidate.windowToken != null) {
                        focused = candidate
                        true
                    } else false
                }
            }
            return checkNotNull(focused) { "Expected an attached, window-focused Compose owner: $tag" }
        }
        val original = awaitFocusedOwner("measure-options")
        parameters()
        val firstSheet = awaitFocusedOwner("measure-inputs", setOf(original))
        compose.runOnIdle { assertTrue(firstSheet.rootView !== original.rootView) }
        // StillKeyboard intercepts only the platform keyboard; actual field and window focus
        // remain required. The empty target must really take focus.
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("measure-target") and isFocused()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("measure-target").assertIsDisplayed().assertIsFocused()
            .performTextReplacement("site.fixture")
        confirm()
        // Verify actual old sheet disposal AND the original window regained focus.
        compose.waitUntil(10_000) {
            val noSheet = listOf("measure-target", "measure-inputs", "measure-confirm").all {
                compose.onAllNodesWithTag(it, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
            noSheet && compose.runOnIdle {
                !firstSheet.isAttachedToWindow && original.isAttachedToWindow && original.hasWindowFocus()
            }
        }
        waitForTag("tls-verdict")
        assertEquals(listOf("tls site.fixture:443"), source.calls.toList())
        parameters()
        val secondSheet = awaitFocusedOwner("measure-inputs", setOf(original, firstSheet))
        compose.runOnIdle { assertTrue(secondSheet.rootView !== original.rootView) }
        // Wait for the real reopened sheet to own window focus before checking that
        // an already populated field does not acquire focus, even after another frame.
        compose.waitForIdle()
        val filled = compose.onNodeWithTag("measure-target")
        filled.assertIsDisplayed().assert(hasText("site.fixture")).assertIsNotFocused()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(secondSheet.isAttachedToWindow && secondSheet.hasWindowFocus()) }
        filled.assert(hasText("site.fixture")).assertIsNotFocused()
    }

    @Test fun certificateProblemsAreNamed() {
        val source = Fixture().apply { problems = listOf(TlsReport.Problem.EXPIRED, TlsReport.Problem.NAME) }
        show(source)
        open("tls")
        run()
        compose.onNodeWithTag("measure-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("measure-target").performTextReplacement("site.fixture:8443")
        confirm()
        waitForTag("tls-verdict")
        waitFor(context.getString(R.string.mt_tls_expired))
        waitFor(context.getString(R.string.mt_tls_name))
        compose.onNodeWithTag("certificate").assertDoesNotExist()
        tap("tls-ring-0")
        waitForTag("certificate")
        compose.onNodeWithTag("diagnostic-dismiss").performClick()
        tap("tls-chain")
        waitForTag("certificate")
        compose.onNodeWithTag("certificate").performScrollTo().assertIsDisplayed()
        waitFor("+2")
        assertEquals(listOf("tls site.fixture:8443"), source.calls.toList())
    }

    @Test fun pathCanTargetANodeServer() {
        val source = Fixture()
        show(source)
        open("path")
        parameters()
        compose.onNodeWithTag("line-node").performScrollTo().performClick()
        waitFor("Fixture A")
        compose.onNodeWithText("Fixture A").performClick()
        confirm()
        waitForTag("trace-result")
        waitFor("1.2 ms · 2/3")
        waitFor(context.getString(R.string.mt_unreached))
        compose.onNode(hasTestTag("mtu-result")).performScrollTo()
        waitFor("1400")
        tap("hop-1")
        waitForTag("hop-details")
        waitFor("192.0.2.1")
        waitFor("1.4 ms")
        compose.onNodeWithTag("diagnostic-dismiss").performClick()
        tap("trace-hop-1")
        waitForTag("hop-details")
        waitFor("1.4 ms")
        assertEquals(listOf("trace Fixture A ", "mtu Fixture A "), source.calls.toList())
    }

    @Test fun everyToolStopsThenCompletesWithTheChosenParameters() {
        var selected by mutableStateOf(MeasureTool.COMPARE)
        val source = Fixture().apply { waitForUpload = CompletableDeferred(Unit) }
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme {
                    StillKeyboard {
                        androidx.compose.runtime.key(selected) {
                            when (selected) {
                                MeasureTool.COMPARE -> CompareScreen(source, nodes) {}
                                MeasureTool.SPEED -> SpeedScreen(source, nodes) {}
                                MeasureTool.TLS -> TlsScreen(source, nodes) {}
                                MeasureTool.UDP -> UdpScreen(source, nodes) {}
                                MeasureTool.PATH -> PathScreen(source, nodes) {}
                                MeasureTool.BATCH, MeasureTool.ENTRIES ->
                                    NodeBatchScreen(source, nodes, selected == MeasureTool.BATCH, {}, metered = { false })
                            }
                        }
                    }
                }
            }
        }
        for ((tool, tag) in listOf(
            MeasureTool.COMPARE to "compare-row", MeasureTool.SPEED to "speed-result",
            MeasureTool.UDP to "udp-result", MeasureTool.TLS to "tls-verdict", MeasureTool.PATH to "mtu-result",
            MeasureTool.BATCH to "batch-result", MeasureTool.ENTRIES to "node-matrix",
        )) {
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            compose.runOnIdle {
                selected = tool
                source.calls.clear()
                source.onLoad = {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                }
            }
            parameters()
            when (tool) {
                MeasureTool.BATCH, MeasureTool.ENTRIES -> selectTwo()
                MeasureTool.TLS, MeasureTool.PATH, MeasureTool.COMPARE ->
                    compose.onNodeWithTag("measure-target").performScrollTo().performTextReplacement("example.com")
                else -> Unit
            }
            assertTrue(source.calls.isEmpty())
            if (tool == MeasureTool.TLS) compose.onNodeWithTag("measure-target").performImeAction() else confirm()
            compose.waitUntil(5_000) { started.isCompleted }
            compose.onNodeWithTag("measure-run").assert(hasContentDescription("取消"))
            run()
            compose.waitUntil(5_000) { stopped.isCompleted }
            waitForTag("measure-cancelled")
            compose.runOnIdle { source.onLoad = {} }
            run()
            waitForTag(tag)
            compose.onNodeWithTag("measure-cancelled").assertDoesNotExist()
            assertTrue(source.calls.isNotEmpty())
        }
    }
}
