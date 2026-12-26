package io.weave.client.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.CoreConnectionsSnapshot
import io.weave.client.core.diagnostics.TrafficArchive
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** No service, real app catalog or user archive. Only fixture inputs and the actual composables. */
class ObservationUiRegressionTest {
    @get:Rule val compose = createComposeRule()

    @Composable private fun Shell(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
            WeaveTheme { content() }
        }
    }

    private fun row(id: String) =
        CoreConnection(id, -1, "Fixture", "tcp", "$id.invalid", "", emptyList(), 0, 0, "")

    private val errorLevel: String
        get() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.getString(io.weave.client.R.string.log_error)

    @Test fun compactControlsLeaveAListViewportAndTheirFinalActionReachable() {
        compose.setContent {
            Shell {
                Column(Modifier.height(200.dp)) {
                    DiagnosticControls(reserveRows = true) {
                        Spacer(Modifier.height(240.dp))
                        Text("last control", translate = false)
                    }
                    LazyColumn(Modifier.fillMaxSize().testTag("rows")) {
                        item { Text("retained row", translate = false) }
                    }
                }
            }
        }
        compose.onNodeWithTag("rows").assertHeightIsAtLeast(79.dp)
        compose.onNodeWithText("last control").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("retained row").assertIsDisplayed()
    }

    @Test fun overviewAndStateAreValidRowIdsAndFilterKeepsTheCorrectRowAction() {
        val closed = AtomicReference<String>()
        val snapshot = CoreConnectionsSnapshot(
            listOf(row("overview").copy(hasMeasuredCounters = true, downloadBytes = 100), row("state")), 0, 100,
        )
        compose.setContent {
            StillKeyboard { Shell { ConnectionsScreen({}, { snapshot }, { closed.set(it); true }, { false }) } }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("traffic-flow").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("connections-overview").assertIsDisplayed()
        compose.onNodeWithText("overview.invalid").assertIsDisplayed()
        compose.onNodeWithTag("socket-query").assertDoesNotExist()
        compose.onNodeWithTag("socket-search").performClick()
        val search = compose.onNode(hasSetTextAction())
        search.performTextReplacement("no match")
        compose.onNodeWithText("没有匹配的连接").assertExists()
        search.performTextReplacement("state.invalid")
        compose.onNode(hasText("state.invalid") and !hasSetTextAction()).assertIsDisplayed().performClick()
        compose.onNodeWithTag("socket-close").performScrollTo().performClick()
        compose.waitUntil(5_000) { closed.get() == "state" }
    }

    @Test fun flowFiltersToggleAndCloseOnlyTheChosenSocketFromItsSheet() {
        val closed = AtomicReference<String>()
        val direct = row("first").copy(uid = 45001, chain = listOf("DIRECT"), destination = "first.example.com:443",
            downloadBytes = 150, hasMeasuredCounters = true)
        val other = direct.copy(id = "second", uid = 45002, destination = "second.example.com:80",
            chain = listOf("weave:12345678:Example"), downloadBytes = 75, startedAt = "2025-01-01T00:00:00Z",
            rule = "Domain · second.example.com")
        compose.setContent {
            Shell {
                ConnectionsScreen({}, { CoreConnectionsSnapshot(listOf(direct, other), 0, 225) },
                    { closed.set(it); true }, { false })
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("flow-app-45001").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("暂停").performClick()
        val app = compose.onNodeWithTag("flow-app-45001")
        app.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        app.assertIsSelected()
        compose.onNodeWithText("first.example.com").assertIsDisplayed()
        compose.onNodeWithText("second.example.com").assertDoesNotExist()
        app.performClick().assertIsNotSelected()
        compose.onNodeWithText("second.example.com").assertIsDisplayed()
        val exit = compose.onNodeWithTag("flow-exit-1")
        exit.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("first.example.com").assertDoesNotExist()
        compose.onNodeWithText("second.example.com").performClick()
        compose.onNodeWithText("second.example.com:80").assertExists()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNode(hasText(context.getString(R.string.rec_down)) and hasText("75 B")).assertExists()
        compose.onNodeWithText(context.getString(R.string.rec_elapsed)).assertExists()
        compose.onNodeWithText(context.getString(R.string.rec_started)).assertExists()
        compose.onNodeWithText("Domain · Example").assertExists()
        compose.onNodeWithText("Domain · second.example.com", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("socket-close").performScrollTo().performClick()
        compose.waitUntil(5_000) { closed.get() == "second" }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("first.example.com").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("second.example.com").assertDoesNotExist()
    }

    @Test fun aFailedRefreshDisablesActionsOnTheLastDisplayedSnapshot() {
        val reads = AtomicInteger()
        compose.setContent {
            Shell {
                ConnectionsScreen({}, {
                    if (reads.incrementAndGet() > 1) throw IOException("fixture read")
                    CoreConnectionsSnapshot(listOf(row("sample")), 0, 0)
                }, { false }, { false })
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("sample.invalid").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("断开全部").assertIsEnabled()
        compose.mainClock.advanceTimeBy(2_500)
        compose.waitUntil(10_000) { reads.get() >= 2 }
        compose.onNodeWithContentDescription("断开全部").assertIsNotEnabled()
        compose.onNodeWithText("sample.invalid").performClick()
        compose.onNodeWithTag("socket-close").assertIsNotEnabled()
    }

    @Test fun pendingTotalsAreAbsentAndPausingSurvivesRecreation() {
        val reads = AtomicInteger()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            Shell {
                ConnectionsScreen({}, { reads.incrementAndGet(); awaitCancellation() }, { false }, { false })
            }
        }
        compose.waitUntil(5_000) { reads.get() > 0 }
        compose.onNodeWithText("↑ 0 B", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("暂停").performClick()
        compose.onNodeWithContentDescription("继续").assertIsDisplayed()
        val count = reads.get()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("继续").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals(count, reads.get())
    }

    @Test fun logFailureIsNotRestoredAsAUserPause() {
        val starts = AtomicInteger()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            Shell {
                LogsScreen({}) { _, _ ->
                    if (starts.incrementAndGet() == 1) throw IOException("fixture stream")
                    awaitCancellation()
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("重试").fetchSemanticsNodes().isNotEmpty() }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(10_000) { starts.get() == 2 }
        compose.onNodeWithContentDescription("暂停").assertIsDisplayed()
        compose.onNodeWithText("日志已暂停").assertDoesNotExist()
    }

    @Test fun pausedLogViewerStaysPausedAcrossLevelChangesAndRecreation() {
        val starts = AtomicInteger()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            Shell { LogsScreen({}) { _, _ -> starts.incrementAndGet(); awaitCancellation() } }
        }
        compose.waitUntil(5_000) { starts.get() > 0 }
        compose.onNodeWithContentDescription("暂停").performClick()
        compose.onNodeWithText(errorLevel).performClick()
        compose.onNodeWithText("日志已暂停").assertExists()
        val count = starts.get()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("继续").assertIsDisplayed()
        compose.onNodeWithText(errorLevel).assertIsSelected()
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals(count, starts.get())
    }

    @Test fun appPickerPasteDoesNotSplitSupplementaryCharacters() {
        compose.setContent { Shell { AppPickerDialog(emptyList(), {}, {}) } }
        val field = compose.onNode(hasSetTextAction())
        val prefix = "文".repeat(99)
        field.performTextReplacement(prefix + "🌙x")
        assertEquals(prefix, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        val whole = "文".repeat(98) + "🌙"
        field.performTextReplacement(whole + "x")
        assertEquals(whole, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test fun historyLoadingDoesNotClaimOffAndRotationKeepsBothFilters() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val archive = TrafficArchive(File.createTempFile("history-fixture-", ".tmp", app.cacheDir))
        val today = TrafficArchive.today()
        val consent = archive.configure(30, today).consent
        val ready = CountDownLatch(1)
        val restoration = StateRestorationTester(compose)
        fun filters() {
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithTag("traffic-retention-30").assertIsSelected() }.isSuccess
            }
            compose.onNodeWithTag("traffic-history-list").performScrollToKey("filters")
        }
        try {
            restoration.setContent {
                Shell { TrafficEvidenceScreen(archive, { ready.await(20, TimeUnit.SECONDS) }, {}) }
            }
            compose.onNodeWithTag("traffic-retention-0").assertIsNotEnabled().assertIsNotSelected()
            ready.countDown()
            filters()
            compose.onNodeWithTag("traffic-view-30").performClick()
            compose.onNodeWithTag("traffic-axis-RULE").performClick()
            compose.onNodeWithTag("traffic-axis-RULE").assertIsSelected()
            restoration.emulateSavedInstanceStateRestore()
            filters()
            compose.onNodeWithTag("traffic-view-30").assertIsSelected()
            compose.onNodeWithTag("traffic-axis-RULE").assertIsSelected()
            assertEquals(consent, archive.read(today).consent)
        } finally {
            ready.countDown()
            archive.configure(0, today)
        }
    }
}
