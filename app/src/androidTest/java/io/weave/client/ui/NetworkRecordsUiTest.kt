package io.weave.client.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
        var tested: DiagnosisTarget? = null
        override suspend fun record() = if (!recording) NetworkRecord() else NetworkRecord(
            enabled = true,
            requests = listOf(
                RecordedRequest(2, 2_000, 5_000, 5_000, "tcp", "slow.fixture", 443, 0, "app.fixture", "Match",
                    listOf("weave:0a1b2c3d:NODE", "group.fixture", "DEFAULT"), 0, 0,
                    RecordedRequest.Outcome.FAILED, FailureReason.TIMEOUT),
                RecordedRequest(1, 1_000, 700, 40, "tcp", "fine.fixture", 443, 0, "app.fixture", "Match", listOf("DIRECT"), 10, 20,
                    RecordedRequest.Outcome.CLOSED, null),
            ),
            queries = listOf(RecordedQuery(3, 1_000, 25, "fine.fixture", "A", RecordedQuery.Source.UPSTREAM, "dns.fixture:853", "DoT",
                listOf("192.0.2.1"), RecordedQuery.Outcome.ANSWERED, null)),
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

    private fun show(source: Fixture, diagnose: Boolean = false, connected: () -> Boolean = { true }) = compose.setContent {
        CompositionLocalProvider(
            LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE,
            LocalExitNames provides { exit -> "My group".takeIf { exit == "group.fixture" } },
        ) {
            WeaveTheme { NetworkRecordsScreen(source, emptyList(), diagnose, connected(), 1L, onDismiss = {}) }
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
        compose.onNodeWithText("Match · 默认出口 → My group → NODE", substring = true).assertExists()
        compose.onNodeWithTag("record-failures").performClick()
        compose.onNodeWithText("fine.fixture", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("record-stop").performClick()
        waitFor(context.getString(R.string.rec_note))
        compose.onNodeWithText("slow.fixture", substring = true).assertDoesNotExist()
        assertFalse(source.recording)
    }

    @Test fun dnsAndRuleTabsShowTheirRows() {
        show(Fixture().apply { recording = true })
        compose.onNodeWithTag("record-tab-dns").performClick()
        waitFor("dns.fixture:853 · DoT · 25 ms")
        compose.onNodeWithTag("record-tab-rules").performClick()
        waitFor("Domain-unused")
        compose.onNodeWithTag("rules-used").performClick()
        waitFor("Match-used")
        compose.onNodeWithText("Domain-unused").assertDoesNotExist()
    }

    @Test fun aFailedRequestOpensTheCheckWithItsAddress() {
        val source = Fixture().apply { recording = true }
        show(source)
        waitFor("slow.fixture")
        compose.onNode(hasText("slow.fixture", substring = true)).performClick()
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
        waitFor(context.getString(R.string.rec_need_vpn))
        compose.onNodeWithText("slow.fixture", substring = true).assertDoesNotExist()
    }
}
