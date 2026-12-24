package io.weave.client.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val MAX_TOOL_INPUT = 96 * 1024

@Composable
internal fun PowerButton(label: Int, tag: String, enabled: Boolean = true, click: () -> Unit) {
    TextButton(onClick = click, enabled = enabled, modifier = Modifier.testTag(tag)) {
        Text(stringResource(label), translate = false)
    }
}

@Composable
internal fun PowerSheet(
    title: Int, dismiss: () -> Unit, busy: Boolean = false, error: Boolean = false,
    apply: (() -> Unit)? = null, action: Int = R.string.power_apply,
    bar: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit,
) {
    WeaveToolScreen(
        title = stringResource(title), onDismiss = { if (!busy) dismiss() }, secure = true, translateTitle = false,
    ) {
        Column(Modifier.weight(1f).padding(horizontal = WeaveUiTokens.screenHorizontal)) {
            bar()
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
            if (error) Text(stringResource(R.string.power_failed), color = MaterialTheme.colorScheme.error, translate = false)
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("power-list"),
                contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
            if (apply != null) Button(
                onClick = apply, enabled = !busy, shape = RoundedCornerShape(WeaveUiTokens.actionRadius),
                modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp).heightIn(min = WeaveUiTokens.actionHeight).testTag("power-apply"),
            ) { Text(stringResource(action), translate = false) }
        }
    }
}

@Composable
internal fun <T> PowerTabs(choices: List<T>, current: T, label: (T) -> Int, select: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in choices) FilterChip(
            selected = current == option, onClick = { select(option) },
            label = { Text(stringResource(label(option)), translate = false) },
        )
    }
}

@Composable
internal fun DocumentInput(text: String, hint: String, update: (String) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            reading = true
            try {
                val value = withContext(Dispatchers.IO) {
                    runCatching {
                        require(uri.scheme == "content")
                        requireNotNull(resolver.openInputStream(uri)).use { stream ->
                            val bytes = java.io.ByteArrayOutputStream()
                            val chunk = ByteArray(4096)
                            while (true) {
                                val n = stream.read(chunk)
                                if (n < 0) break
                                require(n > 0 && bytes.size() + n <= MAX_TOOL_INPUT)
                                bytes.write(chunk, 0, n)
                            }
                            bytes.toByteArray().decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
                        }
                    }
                }
                failed = value.isFailure
                value.onSuccess(update)
            } finally { reading = false }
        }
    }
    OutlinedTextField(
        value = text, onValueChange = { failed = it.length > MAX_TOOL_INPUT; update(if (failed) "" else it) },
        enabled = !reading, isError = failed, modifier = Modifier.fillMaxWidth().testTag("power-input"),
        minLines = 2, maxLines = 5, placeholder = { Text(hint, translate = false) },
    )
    Row {
        PowerButton(R.string.power_file, "power-file", !reading) {
            failed = runCatching { picker.launch(arrayOf("*/*")) }.isFailure
        }
        if (failed) Text(stringResource(R.string.power_failed), color = MaterialTheme.colorScheme.error, translate = false)
    }
}
