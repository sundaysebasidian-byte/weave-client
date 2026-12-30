package io.weave.client.ui

import android.net.Uri
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.core.control.*
import io.weave.client.core.diagnostics.PacketCapture
import io.weave.client.core.quality.NodeReport
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import io.weave.client.watchdogMillis
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ControlToolsUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val timeout = watchdogMillis(local = 5_000, hosted = 60_000)
    private val apps = listOf(InstalledApp("fixture.one", "Fixture One", "F", 0xff336699), InstalledApp("fixture.two", "Fixture Two", "T", 0xff996633))

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) { WeaveTheme { StillKeyboard { content() } } }
    }
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun waitForTag(tag: String) = compose.waitUntil(timeout) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(text: String) = compose.waitUntil(timeout) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    private fun switchIn(tag: String) = compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag(tag)))

    private class Controls(@Volatile var saved: AppControlBook = AppControlBook()) : AppControlSource {
        val calls = CopyOnWriteArrayList<String>()
        @Volatile var broken = false
        @Volatile var access = false
        override fun usageAccess() = access
        @Volatile var running: LiveControls? = LiveControls(emptyMap(), 0, true)
        override suspend fun book(): AppControlBook { check(!broken); return saved }
        override suspend fun put(control: AppControl) { calls += control.encode(); saved = saved.copy(apps = saved.apps.filter { it.packageName != control.packageName } + control) }
        override suspend fun remove(packageName: String) { calls += "remove $packageName"; saved = AppControlBook() }
        override suspend fun reset() { calls += "reset"; broken = false; saved = AppControlBook() }
        override suspend fun setNodeAlerts(on: Boolean) { saved = saved.copy(nodeAlerts = on) }
        override suspend fun live(changed: Boolean): LiveControls? { if (changed) calls += "apply"; return running }
        override suspend fun mates(packageName: String): UidMates? = if (packageName == "fixture.two") null else listOf("fixture.mate")
    }

    @Test fun aLimitIsChosenSavedAppliedAndRemoved() {
        val source = Controls()
        show { AppControlScreen(source, apps, InstalledAppsStatus.READY, connected = true) {} }
        waitForTag("control-add")
        compose.onNodeWithTag("control-add").performClick()
        compose.onNodeWithText("Fixture One").performClick()
        waitForTag("control-save")
        compose.onNodeWithTag("control-save").assertIsNotEnabled()
        waitForText("fixture.mate")
        switchIn("control-offscreen").performClick()
        compose.onNodeWithTag("control-limit").performTextReplacement("1.5")
        compose.onNodeWithTag("control-save").assertIsNotEnabled()
        compose.onNodeWithTag("control-limit").performTextReplacement("500")
        val daily = compose.onNodeWithText(text(R.string.ctl_day)).performScrollTo()
        compose.waitUntil(timeout) { daily.isDisplayed() }
        daily.performClick()
        val stop = switchIn("control-stop").performScrollTo()
        compose.waitUntil(timeout) { stop.isDisplayed() }
        stop.performClick()
        compose.waitUntil(timeout) { compose.onNodeWithTag("control-save").isDisplayed() }
        compose.onNodeWithTag("control-save").assertIsEnabled().performClick()
        waitForTag("control-fixture.one")
        assertEquals(listOf("1;S;${500L shl 20};D;remind", "apply"), source.calls)
        compose.onNodeWithTag("control-fixture.one").performClick()
        waitForTag("control-remove")
        compose.onNodeWithTag("control-remove").performClick()
        waitForText(text(R.string.ctl_empty))
        assertEquals(listOf("remove fixture.one", "apply"), source.calls.takeLast(2))
    }

    @Test fun systemAppsAreRefusedAndLimitsThatDoNotApplyAreCalledOut() {
        val source = Controls(AppControlBook(listOf(AppControl("fixture.one", offScreen = true, metered = true, damaged = true)))).apply { running = null }
        show { AppControlScreen(source, apps, InstalledAppsStatus.READY, connected = true) {} }
        waitForTag("control-not-enforced")
        waitForText(text(R.string.ctl_damaged))
        compose.onNodeWithTag("control-add").performScrollTo().performClick()
        compose.onNodeWithText("Fixture Two").performClick()
        waitForText(text(R.string.ctl_system))
    }

    @Test fun backgroundBlockingNeedsUsageAccessAndTurnsOnOnceItIsGranted() {
        val source = Controls()
        show { AppControlScreen(source, apps, InstalledAppsStatus.READY, connected = true) {} }
        waitForTag("control-add")
        compose.onNodeWithTag("control-add").performClick()
        compose.onNodeWithText("Fixture One").performClick()
        waitForTag("control-save")
        switchIn("control-background").performScrollTo().performClick()
        waitForTag("control-access-open")
        switchIn("control-background").assertIsOff()
        compose.onNodeWithTag("control-save").assertIsNotEnabled()
        source.access = true
        compose.waitUntil(timeout) { compose.onAllNodesWithTag("control-access-open").fetchSemanticsNodes().isEmpty() }
        switchIn("control-background").assertIsOn()
        compose.onNodeWithTag("control-save").assertIsEnabled().performClick()
        waitForTag("control-fixture.one")
        assertEquals("1;B;0;M;stop", source.calls.first())
    }

    @Test fun withdrawnUsageAccessIsShownUntilItIsBack() {
        val source = Controls(AppControlBook(listOf(AppControl("fixture.one", background = true))))
        show { AppControlScreen(source, apps, InstalledAppsStatus.READY, connected = true) {} }
        waitForTag("control-access-lost")
        waitForText(text(R.string.ctl_access_lost, "Fixture One"))
        compose.onNodeWithText(text(R.string.ctl_access_open)).assertIsEnabled()
        source.access = true
        compose.waitUntil(timeout) { compose.onAllNodesWithTag("control-access-lost").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun usageIsShownAndAnUnreadableFileCanBeCleared() {
        val source = Controls(AppControlBook(listOf(AppControl("fixture.one", limitBytes = 10L shl 20)))).apply {
            running = LiveControls(mapOf("fixture.one" to LiveControl(10L shl 20, true, 7, usageKnown = true)), 0, true)
        }
        show { AppControlScreen(source, apps, InstalledAppsStatus.READY, connected = true) {} }
        waitForText("10 MB / 10 MB")
        val row = compose.onNodeWithTag("control-fixture.one").performScrollTo()
        compose.waitUntil(timeout) { row.isDisplayed() }
        row.assert(hasContentDescription(text(R.string.ctl_blocked), substring = true))
            .assert(hasContentDescription(text(R.string.ctl_used, "10 MB", "10 MB"), substring = true))
        compose.onNodeWithText(text(R.string.ctl_refused, "7")).assertDoesNotExist()
        row.performClick()
        waitForText(text(R.string.ctl_refused, "7"))
    }

    @Test fun applicationRowReadsEveryEnabledRestrictionAndOpensTheEditor() {
        val source = Controls(AppControlBook(listOf(AppControl("fixture.one", background = true, metered = true,
            offScreen = true, limitBytes = 20L shl 20, period = LimitPeriod.DAY)))).apply {
            access = true
            running = LiveControls(mapOf("fixture.one" to LiveControl(17L shl 20, true, 1, usageKnown = true)), 0, true)
        }
        show { AppControlScreen(source, apps, InstalledAppsStatus.READY, connected = true) {} }
        waitForText("17 MB / 20 MB")
        val row = compose.onNodeWithTag("control-fixture.one").performScrollTo()
        compose.waitUntil(timeout) { row.isDisplayed() }
        for (label in listOf(R.string.ctl_background, R.string.ctl_metered, R.string.ctl_offscreen,
            R.string.ctl_day, R.string.ctl_stop, R.string.ctl_blocked)) {
            row.assert(hasContentDescription(text(label), substring = true))
        }
        row.performClick()
        waitForTag("control-save")
        switchIn("control-background").assertIsOn()
        switchIn("control-offscreen").assertIsOn()
        switchIn("control-metered").assertIsOn()
    }

    @Test fun remainingQuotaIsShownOnlyWithAnObservedCurrentBaseline() {
        val source = Controls(AppControlBook(listOf(AppControl("fixture.one", limitBytes = 20L shl 20)))).apply {
            running = LiveControls(mapOf("fixture.one" to LiveControl(0L, false, 0)), 0, true)
        }
        show { AppControlScreen(source, apps, InstalledAppsStatus.READY, connected = true) {} }
        waitForText(text(R.string.ctl_usage_unavailable))
        val row = compose.onNodeWithTag("control-fixture.one").performScrollTo()
        row.assert(hasContentDescription(text(R.string.ctl_usage_unavailable), substring = true))
        compose.onNodeWithText("0 B / 20 MB").assertDoesNotExist()
        source.running = LiveControls(mapOf("fixture.one" to LiveControl(17L shl 20, false, 0, usageKnown = true)), 0, true)
        waitForText(text(R.string.ctl_remaining, "3 MB"))
        row.assert(hasContentDescription(text(R.string.ctl_remaining, "3 MB"), substring = true))
        source.running = LiveControls(mapOf("fixture.one" to LiveControl(20L shl 20, true, 1, usageKnown = true)), 0, true)
        waitForText(text(R.string.ctl_remaining, "0 B"))
        row.assert(hasContentDescription(text(R.string.ctl_remaining, "0 B"), substring = true))
    }

    @Test fun anUnreadableFileIsNotShownAsNoLimits() {
        val source = Controls().apply { broken = true }
        show { AppControlScreen(source, apps, InstalledAppsStatus.READY, connected = false) {} }
        waitForTag("control-unreadable")
        assertTrue(compose.onAllNodesWithText(text(R.string.ctl_empty)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(text(R.string.ctl_reset)).performClick()
        waitForText(text(R.string.ctl_empty))
        assertEquals(listOf("reset"), source.calls)
    }

    private class Reports : NodeReportSource {
        @Volatile var kept = 0
        @Volatile var on = false
        val asked = CopyOnWriteArrayList<Int>()
        override suspend fun report(days: Int, nodes: List<ProxyNode>): NodeReport? {
            asked += days
            if (kept == 0) return null
            return NodeReport(days, minOf(days, kept), 5, listOf(
                NodeReport.Row(nodes[0], 6, 17, 18, 88, 12, 5, 1, 0.5, 120,
                    List<Double?>(days - 7) { null } + listOf(1.0, null, 1.0, 1.0, null, 2.0 / 3, 1.0)),
                NodeReport.Row(nodes[1], 1, 0, 3, null, null, 1, 1, null, null, List<Double?>(days - 1) { null } + 0.0),
            ))
        }
        override suspend fun keepMonth() { kept = 31 }
        override suspend fun alerts() = on
        override suspend fun setAlerts(on: Boolean) { this.on = on }
    }

    @Test fun theReportAsksForHistoryThenComparesNodes() {
        val source = Reports()
        val nodes = listOf(ProxyNode("a", "Fixture A", "", "sub", "http", null), ProxyNode("b", "Fixture B", "", "sub", "http", null))
        show { NodeReportScreen(source, nodes) {} }
        waitForText(text(R.string.rpt_off))
        switchIn("report-alerts").assertIsOff().performClick()
        compose.waitUntil(timeout) { source.on }
        switchIn("report-alerts").assertIsOn()
        compose.onNodeWithText(text(R.string.rpt_keep)).performScrollTo().performClick()
        waitForTag("report-node-a")
        waitForText("94.4%")
        compose.onNodeWithTag("report-node-a").performClick()
        waitForText(text(R.string.rpt_poor, "1"))
        compose.onNode(hasText(text(R.string.mt_latency)) and hasText("88 ms")).assertExists()
        compose.onNode(hasText(text(R.string.rpt_spread)) and hasText("12 ms")).assertExists()
        compose.onNode(hasText(text(R.string.rpt_runs)) and hasText("6")).assertExists()
        compose.onNode(hasText(text(R.string.rpt_days)) and hasText("5")).assertExists()
        compose.onNodeWithText(text(R.string.rpt_previous, "${percent(0.5)} · 120 ms")).assertExists()
        compose.onNodeWithTag("diagnostic-dismiss").performClick()
        compose.onNodeWithTag("report-month").performClick()
        compose.waitUntil(timeout) { source.asked.last() == NodeReport.MONTH_DAYS }
    }

    @Test fun dailyCellsAlignForWholeFractionalAndSparseRatesAtLargeFont() {
        val nodes = listOf("a", "b", "c").map { ProxyNode(it, "Fixture $it", "", "sub", "http", null) }
        val reports = Reports().apply { kept = 31 }
        val source = object : NodeReportSource by reports {
            override suspend fun report(days: Int, nodes: List<ProxyNode>): NodeReport {
                val report = checkNotNull(reports.report(days, nodes))
                val full = report.rows.first().copy(successes = 40, attempts = 40, poorDays = 0, previousRate = null, previousMedian = null)
                return report.copy(rows = listOf(full, full.copy(node = nodes[1], successes = 39), report.rows.last().copy(node = nodes[2])))
            }
        }
        val direction = mutableStateOf(LayoutDirection.Ltr)
        show {
            BoxWithConstraints {
                CompositionLocalProvider(
                    LocalDensity provides Density(constraints.maxWidth / 320f, fontScale = 1.5f),
                    LocalLayoutDirection provides direction.value,
                ) { NodeReportScreen(source, nodes) {} }
            }
        }
        fun checkCells() {
            waitForTag("report-node-c")
            compose.waitForIdle()
            val cells = nodes.map {
                compose.onNodeWithTag("report-cells-${it.id}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            }
            assertTrue(cells.first().width > 0)
            cells.drop(1).forEach {
                assertEquals(cells.first().left, it.left, 0.5f)
                assertEquals(cells.first().right, it.right, 0.5f)
            }
        }
        checkCells()
        compose.onNodeWithText(percent(1.0)).assertExists()
        compose.onNodeWithText(percent(0.975)).assertExists()
        compose.onNodeWithTag("report-node-a").performClick()
        waitForText(text(R.string.rpt_days))
        compose.onNodeWithText(text(R.string.rpt_poor, "0")).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.rpt_previous, ""), substring = true).assertDoesNotExist()
        compose.onNodeWithTag("diagnostic-dismiss").performClick()
        compose.runOnIdle { direction.value = LayoutDirection.Rtl }
        compose.onNodeWithTag("report-month").performClick()
        compose.waitUntil(timeout) { reports.asked.last() == NodeReport.MONTH_DAYS }
        checkCells()
    }

    @Test fun dailySuccessRatesAreReadInOrderWithGaps() {
        val nodes = listOf(ProxyNode("a", "Fixture A", "", "sub", "http", null), ProxyNode("b", "Fixture B", "", "sub", "http", null))
        val source = Reports().apply { kept = 31 }
        show { NodeReportScreen(source, nodes) {} }
        val gap = text(R.string.plot_gap)
        val week = listOf(percent(1.0), gap, percent(1.0), percent(1.0), gap, percent(2.0 / 3), percent(1.0))
        waitForTag("report-node-a")
        compose.onNodeWithTag("report-node-a").assert(hasContentDescription(
            text(R.string.plot_days, 7, week.joinToString(", ")), substring = true))
        compose.onNodeWithTag("report-node-b").assert(hasContentDescription(text(R.string.rpt_few), substring = true))
        compose.onNodeWithTag("report-month").performClick()
        val month = text(R.string.plot_days, 30, (List(23) { gap } + week).joinToString(", "))
        compose.waitUntil(timeout) { compose.onAllNodes(hasContentDescription(month, substring = true)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("report-node-a").assert(hasContentDescription(month, substring = true))
    }

    private class Captures : CaptureSource {
        val calls = CopyOnWriteArrayList<String>()
        @Volatile var state = PacketCapture(false, 0, 0, 0, 0, 0, 0, 0, 0, 0, null)
        @Volatile var size = 0L
        override suspend fun status() = state
        override suspend fun start(packageName: String, bytes: Long, seconds: Int): PacketCapture {
            calls += "start $packageName $bytes $seconds"
            state = PacketCapture(true, 10_123, System.currentTimeMillis(), 0, 4, 900, 0, 2, bytes, seconds.toLong(), null)
            size = 900
            return state
        }
        override suspend fun stop(): PacketCapture { calls += "stop"; state = state.copy(running = false, end = PacketCapture.End.USER); return state }
        override suspend fun saved() = size
        override suspend fun export(target: Uri) { calls += "export" }
        override suspend fun delete() { calls += "delete"; size = 0 }
    }

    @Test fun captureNeedsAnAppAndItsFileCanBeDeleted() {
        val source = Captures()
        show { CaptureScreen(source, apps, InstalledAppsStatus.READY, connected = true) {} }
        waitForTag("capture-run")
        compose.onNodeWithTag("capture-run").assertIsEnabled().performClick()
        waitForTag("capture-note")
        compose.onNodeWithTag("capture-note").assert(hasText(text(R.string.cap_note))).assertIsDisplayed()
        compose.onNodeWithTag("capture-confirm").assertIsNotEnabled()
        assertTrue(source.calls.isEmpty())
        compose.onNodeWithTag("capture-app").performClick()
        compose.onNodeWithText("Fixture One").performClick()
        compose.onNodeWithText("1 min").performScrollTo().performClick()
        compose.onNodeWithTag("capture-confirm").performClick()
        waitForText(text(R.string.cap_running))
        assertTrue(compose.onAllNodesWithTag("capture-export").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("capture-plot").assertExists()
        waitForText("900 B")
        compose.onNodeWithTag("capture-run").performClick()
        waitForTag("capture-export")
        waitForText(text(R.string.cap_unknown, "2"))
        compose.onNodeWithTag("capture-delete").performScrollTo().performClick()
        compose.onNodeWithTag("capture-delete-confirm").performClick()
        compose.waitUntil(timeout) { compose.onAllNodesWithTag("capture-delete").fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("start fixture.one ${10L shl 20} 60", "stop", "delete"), source.calls)
    }

    @Test fun aFinishedFileStaysReachableWithoutAConnection() {
        val source = Captures().apply { size = 5_000 }
        show { CaptureScreen(source, apps, InstalledAppsStatus.READY, connected = false) {} }
        waitForTag("capture-export")
        assertTrue(compose.onAllNodesWithTag("capture-run").fetchSemanticsNodes().isEmpty())
    }
}
