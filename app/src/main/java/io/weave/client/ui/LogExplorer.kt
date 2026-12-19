package io.weave.client.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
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
) {
    fun project(rows: List<VisibleLogLine>, redacted: Boolean): List<VisibleLogLine> {
        val term = query.trim()
        if (level == null && term.isEmpty()) return rows
        return rows.filter {
            (level == null || level == it.line.level) && (term.isEmpty() || it.message(redacted).contains(term, ignoreCase = true))
        }
    }
}

@Composable
internal fun LogTools(current: LogView, apply: (LogView) -> Unit) {
    LibraryTools("log-tools", current, LogView(), apply) { draft, update ->
        OutlinedTextField(
            value = draft.query, onValueChange = { update(draft.copy(query = boundedSearchInput(it, 120))) },
            label = { Text(stringResource(R.string.library_logs), translate = false) },
            singleLine = true, modifier = Modifier.fillMaxWidth().testTag("log-query"),
        )
        Text(stringResource(R.string.library_level), translate = false)
        ChoiceChips(listOf(null) + CoreApi.LEVELS, draft.level, { it ?: stringResource(R.string.library_all) }) {
            update(draft.copy(level = it))
        }
    }
}
