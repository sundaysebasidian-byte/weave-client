package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreLogLine
import org.junit.Assert.*
import org.junit.Test

class LogExplorerTest {
    private fun line(id: Long, message: String, level: String = "info") = VisibleLogLine(id, CoreLogLine(level, message))
    private val first = line(1, "DNS 192.0.2.70")
    private val other = line(2, "dns error", "error")
    private val rows = listOf(first, other)

    @Test fun hiddenTermsCannotMatchRawData() {
        val view = LogView("192.0.2.70")
        assertTrue(view.project(rows, true).isEmpty())
        assertEquals(listOf(first), view.project(rows, false))
    }

    @Test fun onlyConsecutiveIdenticalOriginalsFold() {
        val repeated = listOf(first, line(2, first.line.message), line(3, first.line.message),
            line(5, first.line.message), line(6, "DNS 192.0.2.71"), line(7, "DNS 192.0.2.71", "error"))
        assertEquals(mapOf(1L to 3, 2L to 0, 3L to 0), LogView(fold = true).repetitions(repeated))
        assertTrue(LogView().repetitions(repeated).isEmpty())
    }

    @Test fun clipboardIsAlwaysRedactedAndExcludesNonMatches() {
        val selected = LogView("192.0.2.70").project(rows, false)
        val output = redactedResults(selected, mapOf(1L to 2)) {}
        assertFalse(output.contains("192.0.2.70"))
        assertFalse(output.contains("error"))
        assertTrue(output.contains("×2"))
    }

    @Test fun levelSelectionKeepsBufferAndOrder() {
        assertEquals(listOf(other), LogView(" DNS ", "error").project(rows, true))
        assertSame(rows, LogView().project(rows, true))
    }
}
