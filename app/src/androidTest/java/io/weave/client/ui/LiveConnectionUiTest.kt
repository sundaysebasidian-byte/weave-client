package io.weave.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.CoreConnectionsSnapshot
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveConnectionUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun latencyAndTrafficStayLeftToRightInNarrowRtlRows() {
        compose.setContent {
            FixtureShell(fontScale = 1.5f) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(Modifier.requiredWidth(280.dp)) {
                        DiagnosticRow("example.com", "3.7 KB", "example.com", {}, live = true) {}
                        WeaveMetricGrid(listOf(WeaveMetric("زمن الاستجابة", "48 ms")))
                    }
                }
            }
        }
        for (text in listOf("3.7 KB", "48 ms")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            val layout = layouts.single()
            // hasVisualOverflow compares against the paragraph's maximum width, so it is true for any short LTR text here.
            assertFalse(layout.isLineEllipsized(0))
            assertFalse(layout.didOverflowHeight)
            assertTrue(layout.getLineLeft(0) >= 0f && layout.getLineRight(0) <= layout.size.width)
            assertEquals(ResolvedTextDirection.Ltr, layout.getParagraphDirection(0))
            assertTrue(layout.getBoundingBox(0).left < layout.getBoundingBox(text.lastIndex).left)
        }
    }

    @Test fun summaryNeverLeavesTheCountOnItsOwnAtLargeFont() {
        val width = mutableStateOf(320)
        val direction = mutableStateOf(LayoutDirection.Ltr)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                FixtureShell(fontScale = 1.5f) {
                    Box(Modifier.requiredWidth(width.value.dp)) {
                        ConnectionSummary(requireNotNull(connectionSummaryLabel(
                            Long.MAX_VALUE to 1023L, 4096, 9000, 1234, direction.value == LayoutDirection.Rtl,
                        )))
                    }
                }
            }
        }
        for (w in listOf(320, 640)) for (dir in LayoutDirection.entries) {
            compose.runOnIdle { width.value = w; direction.value = dir }
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithTag("connection-summary").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                assertTrue(it(layouts))
            }
            val layout = layouts.single()
            val text = layout.layoutInput.text.text
            assertFalse(layout.hasVisualOverflow)
            assertTrue(layout.lineCount in 1..2)
            if (w == 640) assertEquals(1, layout.lineCount)
            assertEquals(layout.getLineForOffset(text.indexOf('↓')), layout.getLineForOffset(text.indexOf("1234/13096")))
            assertEquals(ResolvedTextDirection.Ltr, layout.getBidiRunDirection(text.indexOf("1234/13096")))
            if (dir == LayoutDirection.Rtl) {
                assertEquals(ResolvedTextDirection.Rtl, layout.getParagraphDirection(0))
                assertTrue(layout.getBoundingBox(text.indexOf('↓')).left > layout.getBoundingBox(text.indexOf("1234/13096")).left)
            }
        }
    }

    @Test fun appInstalledAfterTheConnectionIsNotItsOwnerOrASearchMatch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uid = android.os.Process.myUid()
        val label = context.packageManager.getApplicationLabel(context.applicationInfo).toString()
        val rows = listOf(
            CoreConnection("old", uid, "", "tcp", "old.fixture:443", "", emptyList(),
                0, 0, "2000-01-01T00:00:00Z"),
            CoreConnection("recent", uid, "", "tcp", "new.fixture:443", "", emptyList(),
                0, 0, java.time.Instant.now().toString()),
        )
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme {
                    ConnectionsScreen(
                        onDismiss = {},
                        read = { CoreConnectionsSnapshot(rows, 0, 0) },
                        close = { false }, closeAll = { false },
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(label, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("old.fixture") and hasContentDescription("UID $uid", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("new.fixture").assert(hasContentDescription(label, substring = true))
        compose.onNodeWithTag("socket-search").performClick()
        compose.onNodeWithTag("socket-query").performTextInput(label)
        compose.onNodeWithText("new.fixture").assertIsDisplayed()
        compose.onNodeWithText("old.fixture").assertDoesNotExist()
    }

    @Test fun largeLiveSearchDoesNotFlashLoadingWhenOnlyCountersChange() {
        val rows = mutableStateOf(List(500) { i ->
            CoreConnection("socket$i", 31, "", "tcp", "host$i.test", "", emptyList(), 0, 0,
                "2026-01-01T00:00:00Z")
        })
        val labels = mutableStateOf(mapOf(31 to ConnectionLabel("Reader", java.time.Instant.EPOCH)))
        val prepared = mutableStateOf<ConnectionMatches?>(null)
        val term = mutableStateOf("Reader")
        val rendered = java.util.concurrent.CopyOnWriteArrayList<Long?>()
        compose.setContent {
            val result = rememberFilteredConnections(rows.value, term.value, labels.value, prepared.value)
            SideEffect { rendered.add(result?.let { it.firstOrNull()?.downloadBytes ?: -1L }) }
        }
        compose.waitUntil(5_000) { rendered.lastOrNull() == 0L }
        val next = rows.value.map { it.copy(downloadBytes = 42) }
        val matches = kotlinx.coroutines.runBlocking { ConnectionMatches.prepare(next, term.value, labels.value) }
        compose.runOnIdle {
            rendered.clear()
            rows.value = next
            prepared.value = matches
        }
        compose.waitUntil(5_000) { rendered.lastOrNull() == 42L }
        assertEquals(listOf(42L), rendered.distinct())
        compose.runOnIdle { labels.value = mapOf(31 to ConnectionLabel("Editor", java.time.Instant.EPOCH)) }
        compose.waitUntil(5_000) { rendered.lastOrNull() == -1L }
        compose.runOnIdle { term.value = "Editor" }
        compose.waitUntil(5_000) { rendered.lastOrNull() == 42L }
    }

    @Test fun disconnectedSessionDiscardsRowsAndDoesNotPollAnIdleCore() {
        val reads = AtomicInteger()
        val revision = mutableStateOf<Long?>(1)
        val host = mutableStateOf("old.fixture:443")
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme {
                    ConnectionsScreen(
                        onDismiss = {},
                        read = {
                            reads.incrementAndGet()
                            CoreConnectionsSnapshot(listOf(CoreConnection("id", -1, "Fixture", "tcp",
                                host.value, "", emptyList(), 0, 0, "")), 0, 0)
                        },
                        close = { false }, closeAll = { false }, sessionRevision = revision.value,
                    )
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("old.fixture").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("old.fixture").assertIsDisplayed()
        compose.runOnIdle { revision.value = null }
        val needsConnection = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
            .getString(io.weave.client.R.string.rec_need_vpn)
        compose.onNodeWithText(needsConnection).assertIsDisplayed()
        compose.onNodeWithText("old.fixture").assertDoesNotExist()
        val stopped = reads.get()
        compose.mainClock.advanceTimeBy(6_000)
        assertEquals(stopped, reads.get())
        compose.runOnIdle {
            host.value = "new.fixture:443"
            revision.value = 2
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("new.fixture").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("new.fixture").assertIsDisplayed()
    }

    @Test fun pauseRetainsRowsAndBulkCloseRequiresConfirmation() {
        val attempts = AtomicInteger()
        val row = CoreConnection("row", -1, "Fixture app", "tcp", "fixture.test:443",
            "", emptyList(), 0, 0, "")
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme {
                    ConnectionsScreen(
                        onDismiss = {},
                        read = { CoreConnectionsSnapshot(listOf(row), 0, 0) },
                        close = { false },
                        closeAll = { attempts.incrementAndGet() > 1 },
                    )
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("fixture.test").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("fixture.test").assertIsDisplayed()
        compose.onNodeWithContentDescription("暂停").performClick()
        compose.onNodeWithText("连接列表已暂停").assertIsDisplayed()
        compose.onNodeWithContentDescription("断开全部").performClick()
        compose.onNodeWithText("断开全部连接？").assertIsDisplayed()
        assertEquals(0, attempts.get())
        compose.onNodeWithText("取消").performClick()
        assertEquals(0, attempts.get())
        compose.onNodeWithContentDescription("断开全部").performClick()
        compose.onNodeWithText("断开全部").performClick()
        compose.onNodeWithText("断开连接失败").assertIsDisplayed()
        compose.onNodeWithText("fixture.test").assertIsDisplayed()
        compose.onNodeWithContentDescription("断开全部").performClick()
        compose.onNodeWithText("断开全部").performClick()
        compose.onNodeWithText("当前没有活动连接").assertIsDisplayed()
        assertEquals(2, attempts.get())
    }
}
