package io.weave.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The ways to bring a subscription in. */
internal enum class ImportEntry { LINK, SCAN, IMAGE, FILE }

/** Activity ViewModel only. No Bundle, SavedStateHandle, persistent storage or printable payload. */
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

// A hint only: rewriting even one character could change a password, token or node name.
// Bound the live check independently of the actual import limit for multi-MiB pasted configs.
private val linkPrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]{0,31}[:：][/／][/／]")
internal fun hasWideLinkPunctuation(input: String): Boolean =
    input.take(4096).lineSequence().any { line ->
        val value = line.trimStart()
        linkPrefix.containsMatchIn(value) &&
            value.takeWhile { it != '#' && it != '?' }.any { it in "：／＠＃？．。" }
    }
