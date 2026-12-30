package io.weave.client.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.core.diagnostics.*
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NetworkRecordsUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class Fixture : NetworkRecordSource {
        var recording = false
        var recentCount = 0
        var includeNeutral = false
        var includeSources = false
        var rule: ConnectionSeed? = null
        var tested: DiagnosisTarget? = null
        override suspend fun record() = if (!recording) NetworkRecord() else NetworkRecord(
            enabled = true,
            requests = listOf(
                RecordedRequest(2, 2_000, 5_000, 5_000, "tcp", "slow.fixture", 443, 0, "app.fixture", "Match",
                    listOf("weave:0a1b2c3d:NODE", "group.fixture", "DEFAULT"), 0, 0,
                    RecordedRequest.Outcome.FAILED, FailureReason.TIMEOUT),
                RecordedRequest(1, 1_000, 700, 40, "tcp", "fine.fixture", 443, 0, "app.fixture", "Match", listOf("DIRECT"), 10, 20,
                    RecordedRequest.Outcome.CLOSED, null),
            ) + if (includeNeutral) listOf(
                RecordedRequest(4, 3_000, 0, 0, "tcp", "blocked.example.com", 443, 0, "", "Domain",
                    listOf("REJECT"), 0, 0, RecordedRequest.Outcome.REJECTED, FailureReason.REJECTED)
            ) else List(recentCount) { index ->
                RecordedRequest(10L + index, 120_000L + index, 20, 5, "tcp", "n$index.example.com", 443,
                    0, "", "Match", listOf("DIRECT"), 1, 10, RecordedRequest.Outcome.CLOSED, null)
            },
            queries = listOf(RecordedQuery(3, 1_000, 25, "fine.fixture", "A", RecordedQuery.Source.UPSTREAM, "dns.fixture:853", "DoT",
                listOf("192.0.2.1"), RecordedQuery.Outcome.ANSWERED, null)) + (if (includeNeutral) listOf(
                RecordedQuery(5, 2_000, 0, "empty.example.com", "AAAA", RecordedQuery.Source.CACHE, "", "",
                    emptyList(), RecordedQuery.Outcome.EMPTY, null)
            ) else emptyList()) + if (includeSources) listOf(
                RecordedQuery(6, 1_100, 0, "fake.fixture", "A", RecordedQuery.Source.FAKE_IP, "", "",
                    listOf("198.18.0.1"), RecordedQuery.Outcome.ANSWERED, null),
                RecordedQuery(7, 1_200, 0, "hosts.fixture", "A", RecordedQuery.Source.HOSTS, "", "",
                    listOf("192.0.2.2"), RecordedQuery.Outcome.ANSWERED, null),
                RecordedQuery(8, 1_300, 17, "unknown.fixture", "A", RecordedQuery.Source.UNKNOWN, "", "",
                    emptyList(), RecordedQuery.Outcome.ANSWERED, null),
            ) else emptyList(),
        )
        override suspend fun start(): Boolean { recording = true; return true }
        override suspend fun stop(): Boolean { recording = false; return true }
        override suspend fun rules() = RuleUsage(2, 1,
            listOf(RuleUse(0, "Match-used", "DIRECT", 7, 1_000, true)), listOf(RuleUse(1, "Domain-unused", "NODE", 0, 0, true)))
        override suspend fun diagnose(target: DiagnosisTarget, app: InstalledApp?): ConnectionDiagnosis {
            tested = target
            val ok = DiagnosisStep(DiagnosisStep.State.OK, 20)
            return ConnectionDiagnosis(true, ok, "Match", listOf("NODE"), ConnectionDiagnosis.Exit.PROXY, ok,
                DiagnosisStep(DiagnosisStep.State.FAILED, 6_000, FailureReason.TIMEOUT), false)
        }
    }

    private fun show(source: Fixture, diagnose: Boolean = false, direction: LayoutDirection = LayoutDirection.Ltr,
        connected: () -> Boolean = { true }) = compose.setContent {
        CompositionLocalProvider(
            LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE,
            LocalConnectionRule provides { seed -> source.rule = seed },
            LocalExitNames provides { exit -> "My group".takeIf { exit == "group.fixture" } },
        ) {
            StillKeyboard {
                WeaveTheme {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        NetworkRecordsScreen(source, emptyList(), diagnose, connected(), 1L, onDismiss = {})
                    }
                }
            }
        }
    }

    private fun waitFor(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun recordingIsOffUntilStartedAndStopForgetsRows() {
        val source = Fixture()
        show(source)
        waitFor(context.getString(R.string.rec_note))
        assertFalse(source.recording)
        compose.onNodeWithTag("record-start").performClick()
        waitFor("slow.fixture")
        compose.onNodeWithText("fine.fixture", substring = true).assertIsDisplayed()
        compose.onNodeWithText("slow.fixture").performClick()
        compose.onNodeWithText("Match · 默认出口 → My group → NODE", substring = true).assertExists()
        compose.onNodeWithTag("diagnostic-dismiss").performClick()
        compose.onNodeWithTag("record-failures").performClick()
        compose.onNodeWithText("fine.fixture", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("record-stop").performClick()
        waitFor(context.getString(R.string.rec_note))
        compose.onNodeWithText("slow.fixture", substring = true).assertDoesNotExist()
        assertFalse(source.recording)
    }

    private fun chart() = compose.onNodeWithTag("record-chart").also {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("record-chart").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun neutralRecordsKeepTheOriginalFailureFiltersAndAccessibleCounts() {
        show(Fixture().apply { recording = true; includeNeutral = true })
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 3, 1))
        compose.onNodeWithText(context.getString(R.string.rec_rejected)).assertIsDisplayed()
        compose.onNodeWithTag("record-failures").performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 1, 1))
        compose.onNodeWithText("blocked.example.com").assertDoesNotExist()
        compose.onNodeWithText("slow.fixture").assertIsDisplayed()
        compose.onNodeWithTag("record-tab-dns").performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 1, 0))
        compose.onNodeWithText("empty.example.com").assertIsDisplayed()
        compose.onNodeWithText("fine.fixture").assertDoesNotExist()
        compose.onNodeWithTag("record-failures").performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 2, 0))
        compose.onNodeWithText("fine.fixture").assertIsDisplayed()
    }

    @Test fun dnsRecordingCanSeparateRemoteLocalAndUnknownWithoutChangingOtherTabs() {
        val source = Fixture().apply { recording = true; includeNeutral = true; includeSources = true }
        show(source)
        compose.onNodeWithTag("record-tab-dns").performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 5, 0))
        compose.onNodeWithTag("dns-source-upstream").performScrollTo().performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 1, 0))
        compose.onNodeWithText("fine.fixture").assertExists()
        compose.onNodeWithText("unknown.fixture").assertDoesNotExist()
        compose.onNodeWithTag("dns-source-local").performScrollTo().performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 3, 0))
        compose.onNodeWithText("fine.fixture").assertDoesNotExist()
        compose.onNodeWithTag("record-failures").performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 1, 0))
        compose.onNodeWithText("empty.example.com").assertExists()
        compose.onNodeWithTag("record-failures").performClick()
        compose.onNodeWithTag("dns-source-unknown").performScrollTo().performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 1, 0))
        compose.onNodeWithText("unknown.fixture").assertExists()
        compose.onNodeWithTag("record-tab-requests").performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 3, 1))
        compose.onNodeWithTag("record-tab-dns").performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 1, 0))
        compose.onNodeWithTag("dns-source-all").performScrollTo().performClick()
        chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 5, 0))
        assertEquals(null, source.tested)
        assertTrue(source.recording)
    }

    @Test fun histogramOffersTimeJumpsOnOneAccessibleNode() {
        show(Fixture().apply { recording = true; recentCount = 120 })
        val node = chart().assertContentDescriptionEquals(context.getString(R.string.plot_records, 122, 1))
            .fetchSemanticsNode()
        assertTrue(node.children.isEmpty())
        val actions = node.config[SemanticsActions.CustomActions]
        assertEquals(2, actions.size)
        compose.runOnIdle { assertTrue(actions.first().action()) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("minute-0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("slow.fixture").assertIsDisplayed()
    }

    @Test fun histogramScrollsToTheMinuteOfTheSelectedBin() {
        val source = Fixture().apply { recording = true; recentCount = 120 }
        show(source)
        val histogram = chart()
        compose.onNodeWithTag("minute-0").assertDoesNotExist()
        histogram.performTouchInput { click(Offset(width * 0.2f, center.y)) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("minute-0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("minute-0").assertIsDisplayed()
        compose.onNodeWithText("slow.fixture").assertIsDisplayed()
        compose.onNodeWithTag("record-chart").assertDoesNotExist()
    }

    @Test fun rtlHistogramHasOldestIntervalOnRight() {
        show(Fixture().apply { recording = true; recentCount = 120 }, direction = LayoutDirection.Rtl)
        val histogram = chart()
        compose.onNodeWithTag("minute-0").assertDoesNotExist()
        histogram.performTouchInput { click(Offset(width * 0.8f, center.y)) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("minute-0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("minute-0").assertIsDisplayed()
        compose.onNodeWithText("slow.fixture").assertIsDisplayed()
    }

    @Test fun dnsAndRuleTabsShowTheirRows() {
        show(Fixture().apply { recording = true })
        compose.onNodeWithTag("record-tab-dns").performClick()
        waitFor("25 ms")
        compose.onNodeWithText("fine.fixture").performClick()
        waitFor("dns.fixture:853 · DoT")
        compose.onNode(hasText(context.getString(R.string.rec_elapsed)) and hasText("25 ms")).assertExists()
        compose.onNodeWithText(context.getString(R.string.rec_query_time)).assertExists()
        compose.onNodeWithTag("diagnostic-dismiss").performClick()
        compose.onNodeWithTag("record-tab-rules").performClick()
        waitFor("Domain-unused")
        compose.onNodeWithTag("rules-used").performClick()
        waitFor("Match-used")
        compose.onNodeWithText("Domain-unused").assertDoesNotExist()
        compose.onNodeWithText("Match-used").performClick()
        waitFor(context.getString(R.string.rec_hit_count))
        compose.onNode(hasText(context.getString(R.string.rec_hit_count)) and hasText("7")).assertExists()
        compose.onNodeWithText(context.getString(R.string.rec_last)).assertExists()
    }

    @Test fun closedRequestShowsMeasuredBytesDurationAndSetupTime() {
        show(Fixture().apply { recording = true })
        waitFor("fine.fixture")
        compose.onNodeWithText("fine.fixture").performClick()
        waitFor(context.getString(R.string.rec_up))
        compose.onNodeWithText("fine.fixture:443").assertExists()
        compose.onNode(hasText(context.getString(R.string.rec_up)) and hasText("10 B")).assertExists()
        compose.onNode(hasText(context.getString(R.string.rec_down)) and hasText("20 B")).assertExists()
        compose.onNode(hasText(context.getString(R.string.rec_elapsed)) and hasText("700 ms")).assertExists()
        compose.onNode(hasText(context.getString(R.string.rec_setup)) and hasText("40 ms")).assertExists()
        compose.onNodeWithText("Match · 直连").assertExists()
    }

    @Test fun requestAndDnsSheetsKeepRuleSeedsAndNeverRunACheckOnOpen() {
        val source = Fixture().apply { recording = true }
        show(source)
        waitFor("slow.fixture")
        compose.onNodeWithText("slow.fixture").performClick()
        compose.onNodeWithTag("record-check").assertExists()
        compose.onNodeWithTag("record-rule").performScrollTo().performClick()
        assertEquals(ConnectionSeed("slow.fixture:443", "tcp", 0, 2_000L,
            listOf("weave:0a1b2c3d:NODE", "group.fixture", "DEFAULT")), source.rule)
        compose.onNodeWithTag("record-tab-dns").performClick()
        waitFor("25 ms")
        compose.onNodeWithText("fine.fixture").performClick()
        compose.onNodeWithTag("record-rule").performScrollTo().performClick()
        assertEquals(ConnectionSeed("fine.fixture", "", 0, 1_000L, emptyList()), source.rule)
        assertEquals(null, source.tested)
    }

    @Test fun aFailedRequestOpensTheCheckWithItsAddress() {
        val source = Fixture().apply { recording = true }
        show(source)
        waitFor("slow.fixture")
        compose.onNode(hasText("slow.fixture", substring = true)).performClick()
        compose.onNodeWithTag("record-check").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("diagnosis-run").performClick()
        waitFor(context.getString(R.string.diag_v_target))
        assertEquals(DiagnosisTarget("slow.fixture", 443), source.tested)
    }

    @Test fun invalidAddressCannotBeChecked() {
        show(Fixture(), diagnose = true)
        compose.waitForIdle()
        compose.onNodeWithTag("diagnosis-run").assertIsNotEnabled()
        compose.onNodeWithTag("diagnosis-input").performTextInput("not a host")
        compose.onNodeWithTag("diagnosis-run").assertIsNotEnabled()
        compose.onNodeWithTag("diagnosis-input").performTextReplacement("ok.fixture")
        compose.onNodeWithTag("diagnosis-run").performClick()
        waitFor(context.getString(R.string.diag_v_target))
        // A focused field would keep the keyboard over the result.
        compose.onNodeWithTag("diagnosis-input").assertIsNotFocused()
    }

    @Test fun reportPreviewHasNoHostNames() {
        show(Fixture().apply { recording = true })
        waitFor("slow.fixture")
        compose.onNodeWithTag("record-report").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("network report v1", substring = true).fetchSemanticsNodes().isNotEmpty() }
        val text = compose.onNodeWithTag("report-text").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text]
            .joinToString("\n") { it.text }
        assertTrue(text, "requests=2" in text)
        assertFalse(text, "fixture" in text)
    }

    @Test fun disconnectingRemovesEveryRow() {
        val connected = mutableStateOf(true)
        show(Fixture().apply { recording = true }) { connected.value }
        waitFor("slow.fixture")
        connected.value = false
        waitFor(context.getString(R.string.sp_offline))
        compose.onNodeWithText("slow.fixture", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("record-report").performClick()
        waitFor("network report v1")
        compose.onNodeWithTag("report-text").assertExists()
    }
}
