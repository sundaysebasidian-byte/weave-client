package io.weave.client.ui

import androidx.compose.foundation.layout.fillMaxWidth
import io.weave.client.core.diagnostics.CoreApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.core.diagnostics.CoreLogLine
import io.weave.client.core.diagnostics.LogRedactor

internal class VisibleLogLine(val id: Long, val line: CoreLogLine) {
    val safeText by lazy { LogRedactor.redact(line.message) }
    fun message(redacted: Boolean) = if (redacted) safeText else line.message
}

internal data class LogView(
    val query: String = "",
    val level: String? = null,
    val fold: Boolean = false,
) {
    fun repetitions(rows: List<VisibleLogLine>): Map<Long, Int> {
        if (!fold) return emptyMap()
        val counts = mutableMapOf<Long, Int>()
        var first: VisibleLogLine? = null
        var lastId = -1L
        for (row in rows) {
            // Neither redaction collisions nor filtered-out events may create a run.
            if (first != null && row.id == lastId + 1 &&
                row.line.level == first.line.level && row.line.message == first.line.message
            ) {
                counts[first.id] = (counts[first.id] ?: 1) + 1
                counts[row.id] = 0
            } else first = row
            lastId = row.id
        }
        return counts
    }

    fun project(rows: List<VisibleLogLine>, redacted: Boolean): List<VisibleLogLine> {
        val term = query.trim()
        if (level == null && term.isEmpty()) return rows
        // Runs on every arriving batch over all retained lines, not only when the query changes.
        val needle = if (term.isEmpty()) null else CaseFoldNeedle(term)
        return rows.filter {
            (level == null || level == it.line.level) && (needle == null || needle.foundIn(it.message(redacted)))
        }
    }
}

@Composable
internal fun LogTools(current: LogView, apply: (LogView) -> Unit) {
    LibraryTools("log-tools", current, LogView(), apply) { draft, update ->
        PrivateInput { OutlinedTextField(
            value = draft.query, onValueChange = { update(draft.copy(query = boundedSearchInput(it, 120))) },
            label = { Text(stringResource(R.string.library_logs), translate = false) },
            singleLine = true, modifier = Modifier.fillMaxWidth().testTag("log-query"),
        ) }
        Text(stringResource(R.string.library_level), translate = false)
        ChoiceChips(listOf(null) + CoreApi.LEVELS, draft.level, { it ?: stringResource(R.string.library_all) }) {
            update(draft.copy(level = it))
        }
        FilterChip(
            selected = draft.fold, onClick = { update(draft.copy(fold = !draft.fold)) },
            modifier = Modifier.testTag("log-fold"),
            label = { Text(stringResource(R.string.library_fold), translate = false) },
        )
    }
}

internal fun redactedResults(
    shown: List<VisibleLogLine>, repeats: Map<Long, Int>, check: () -> Unit,
): String = shown.joinToString("\n") { row ->
    check()
    val count = repeats[row.id]?.let { "×$it " }.orEmpty()
    "$count[${row.line.level}] ${row.safeText}"
}
