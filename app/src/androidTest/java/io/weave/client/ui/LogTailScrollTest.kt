package io.weave.client.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.weave.client.core.diagnostics.CoreLogLine
import io.weave.client.ui.theme.WeaveTheme
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real bounded collector and LazyColumn; the socket alone is replaced. */
@RunWith(AndroidJUnit4::class)
class LogTailScrollTest {
    @get:Rule val compose = createComposeRule()

    private class Stream {
        val lines = Channel<CoreLogLine>(Channel.UNLIMITED)
        val closed = AtomicBoolean(false)
        fun emit(message: String, level: String = "info") = lines.trySend(CoreLogLine(level, message)).getOrThrow()
    }

    private val errorLevel: String
        get() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.getString(io.weave.client.R.string.log_error)

    @Test fun draggingRetainsTheViewportAndJumpResumesTailFollowing() {
        val streams = LinkedBlockingQueue<Stream>()
        compose.setContent {
            WeaveTheme {
                LogsScreen(onDismiss = {}) { _, publish ->
                    withContext(Dispatchers.Default) {
                        val stream = Stream()
                        streams.add(stream)
                        for (line in stream.lines) publish(line)
                    }
                }
            }
        }
        compose.waitUntil("Log producer starts", 10_000) { streams.isNotEmpty() }
        val stream = streams.remove()
        for (index in 1..100) stream.emit("line-$index")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("INFO  line-100").fetchSemanticsNodes().isNotEmpty()
        }
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        list.performTouchInput { swipeDown() }
        compose.onNodeWithText("跳到最新日志").assertIsDisplayed()
        // Stabilize a known viewport after the fling. Wait for publication via the legend
        // rather than testing the viewport before the asynchronous append has reached the UI.
        list.performScrollToIndex(0)
        stream.emit("latest message", level = "warning")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("WARNING", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("INFO  line-1").assertIsDisplayed()
        compose.onNodeWithText("WARN  latest message").assertDoesNotExist()
        compose.onNodeWithText("跳到最新日志").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("WARN  latest message").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("WARN  latest message").assertIsDisplayed()
    }

    @Test fun clearingLiveLogsDetachesTheOldProducerAndShowsOnlyNewRows() {
        val streams = LinkedBlockingQueue<Stream>()
        compose.setContent {
            WeaveTheme {
                LogsScreen(onDismiss = {}) { _, publish ->
                    withContext(Dispatchers.Default) {
                        val stream = Stream()
                        streams.add(stream)
                        try {
                            for (row in stream.lines) publish(row)
                        } finally {
                            stream.lines.cancel()
                            stream.closed.set(true)
                        }
                    }
                }
            }
        }
        fun awaitRow(text: String) {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        compose.waitUntil("Initial producer starts", 10_000) { streams.isNotEmpty() }
        val old = streams.remove()
        old.emit("before clear", level = "error")
        awaitRow("ERRO  before clear")
        compose.onNodeWithText("ERROR", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("清除").performClick()
        compose.waitUntil("Clear detaches the old producer", 10_000) { old.closed.get() && streams.isNotEmpty() }
        val replacement = streams.remove()
        assertNotSame(old, replacement)
        replacement.emit("after clear")
        awaitRow("INFO  after clear")
        compose.onNodeWithText("ERRO  before clear").assertDoesNotExist()
        compose.onNodeWithText("ERROR", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun changingLevelRetiresOldRowsAndLegendBeforeTheNewStreamPublishes() {
        val streams = LinkedBlockingQueue<Pair<String, Stream>>()
        compose.setContent {
            WeaveTheme {
                LogsScreen(onDismiss = {}) { level, publish ->
                    withContext(Dispatchers.Default) {
                        val stream = Stream()
                        streams.add(level to stream)
                        try {
                            for (row in stream.lines) publish(row)
                        } finally {
                            stream.lines.cancel()
                            stream.closed.set(true)
                        }
                    }
                }
            }
        }
        compose.waitUntil("Initial stream", 10_000) { streams.isNotEmpty() }
        val (initialLevel, old) = streams.remove()
        org.junit.Assert.assertEquals("info", initialLevel)
        old.emit("old warning", "warning")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("WARN  old warning").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("WARNING", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(errorLevel).performClick()
        compose.waitUntil("Error filter replaces the old stream", 10_000) { old.closed.get() && streams.isNotEmpty() }
        val (newLevel, current) = streams.remove()
        org.junit.Assert.assertEquals("error", newLevel)
        compose.onNodeWithText("WARN  old warning").assertDoesNotExist()
        compose.onNodeWithText("WARNING", useUnmergedTree = true).assertDoesNotExist()
        current.emit("only new error", "error")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("ERRO  only new error").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("ERROR", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun repeatedTailAtCapacityFollowsAgainAndClearedPausedRowsStayGone() {
        val streams = LinkedBlockingQueue<Stream>()
        compose.setContent {
            WeaveTheme {
                LogsScreen(onDismiss = {}) { _, publish ->
                    withContext(Dispatchers.Default) {
                        val stream = Stream()
                        streams.add(stream)
                        try {
                            for (row in stream.lines) publish(row)
                        } finally {
                            stream.lines.cancel()
                            stream.closed.set(true)
                        }
                    }
                }
            }
        }
        fun awaitRow(message: String, count: Int = 1) {
            val nodes = compose.onAllNodesWithText("INFO  $message")
            compose.waitUntil(15_000) { nodes.fetchSemanticsNodes().size == count }
            nodes[count - 1].assertIsDisplayed()
        }
        fun awaitStream(phase: String): Stream {
            compose.waitUntil(phase, 10_000) { streams.isNotEmpty() }
            return streams.remove()
        }
        val stream = awaitStream("Initial log producer starts")
        for (i in 1..499) stream.emit("message-$i")
        stream.emit("same tail")
        awaitRow("same tail")

        // A fixed-length list already at its bottom could hide a broken effect. Move away
        // and append the same value: neither the row count nor the last row's value changes.
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        list.performScrollToIndex(0)
        compose.onNodeWithText("INFO  message-1").assertIsDisplayed()
        stream.emit("same tail")
        awaitRow("same tail", count = 2)

        compose.onNodeWithContentDescription("暂停").performClick()
        // The first check drives recomposition and proves the UI applied the pause. The
        // second keeps Compose's test clock moving while the actual producer unwinds.
        compose.onNodeWithContentDescription("继续").assertIsDisplayed()
        compose.waitUntil("Paused log producer finishes cancellation", 10_000) { stream.closed.get() }
        list.performScrollToIndex(0)
        compose.onNodeWithText("INFO  message-2").assertIsDisplayed()
        compose.onNodeWithText("INFO  message-1").assertDoesNotExist()
        compose.onNodeWithContentDescription("清除").performClick()
        compose.onNodeWithText("日志已暂停").assertIsDisplayed()
        compose.onNodeWithContentDescription("继续").performClick()
        compose.onNodeWithContentDescription("暂停").assertIsDisplayed()
        val restarted = awaitStream("Resuming starts a new log producer")
        assertNotSame(stream, restarted)
        restarted.emit("after clear")
        awaitRow("after clear")
        compose.onNodeWithText("INFO  message-2").assertDoesNotExist()
    }
}
