package io.weave.client.ui

import java.text.Normalizer
import java.util.Locale

internal object SettingsSearchWords {
    private const val MAX_INPUT_POINTS = 60
    private val spaces = Regex("[\\s\\p{Z}]+")

    // Compatibility folding handles full-width input; do not drop meaningful marks in other scripts.
    fun fold(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('‐', '-')

    fun query(value: String): List<String> = fold(value).split(spaces).filter(String::isNotEmpty)

    /** All words must describe the same row or its category. Other rows cannot supply a word. */
    fun matches(words: List<String>, category: List<String>, row: List<String>): Boolean =
        words.isNotEmpty() && words.all { word ->
            row.any { word in it } || category.any { word in it }
        }

    fun limitInput(value: String): String {
        if (value.length <= MAX_INPUT_POINTS) return value
        // A code point occupies at most two UTF-16 units. Never scan the rest of a large paste.
        if (value.length <= 2 * MAX_INPUT_POINTS && value.codePointCount(0, value.length) <= MAX_INPUT_POINTS) return value
        return value.substring(0, value.offsetByCodePoints(0, MAX_INPUT_POINTS))
    }
}
