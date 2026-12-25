package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The ways to bring a subscription in. */
internal enum class ImportEntry { LINK, SCAN, IMAGE, FILE }

/** The input payload and launch request live only in the Activity ViewModel. */
internal class SubscriptionImportDraft {
    var visible by mutableStateOf(false)
        private set
    var startWith by mutableStateOf<ImportEntry?>(null)
        private set
    var name by mutableStateOf("")
    var text by mutableStateOf("")
    var fromGuide = false
        private set
    var textSubmission by mutableStateOf(true)
    var cameraDenied by mutableStateOf(false)
    var pickerUnavailable by mutableStateOf(false)

    fun open(source: ImportEntry? = null, guide: Boolean = false) {
        if (visible) return
        startWith = source
        fromGuide = guide
        visible = true
    }

    fun consume(source: ImportEntry): Boolean {
        if (startWith != source) return false
        startWith = null
        return true
    }

    fun close() {
        visible = false
        startWith = null
        fromGuide = false
        name = ""
        text = ""
        textSubmission = true
        cameraDenied = false
        pickerUnavailable = false
    }
}

// Restore ordinary form state once. Neither the link nor an entry that launches an
// external picker is ever written to the Activity bundle.
@Composable
internal fun RememberImportForm(draft: SubscriptionImportDraft, canRestore: () -> Boolean) {
    val restored = rememberSaveable(saver = Saver<ImportFormState, String>(
        save = { draft.name.takeIf { draft.visible } },
        restore = { ImportFormState(it) },
    )) { ImportFormState(null) }
    LaunchedEffect(Unit) {
        if (restored.name != null && canRestore() && !draft.visible) {
            draft.open()
            draft.name = restored.name
        }
    }
}

private class ImportFormState(val name: String?)

// A hint only: rewriting even one character could change a password, token or node name.
// Bound the live check independently of the actual import limit for multi-MiB pasted configs.
private val linkPrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]{0,31}[:：][/／][/／]")
internal fun hasWideLinkPunctuation(input: String): Boolean =
    input.take(4096).lineSequence().any { line ->
        val value = line.trimStart()
        linkPrefix.containsMatchIn(value) &&
            value.takeWhile { it != '#' && it != '?' }.any { it in "：／＠＃？．。" }
    }
