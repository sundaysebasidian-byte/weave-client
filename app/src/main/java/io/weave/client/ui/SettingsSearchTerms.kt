package io.weave.client.ui

/** Reuse exact search labels when a row's state or click action changes. Scoped to one locale. */
internal class SettingsSearchTerms(private val translate: (String) -> List<String>) {
    private val terms = LinkedHashMap<String, List<String>>()

    fun forSource(source: String): List<String> = terms[source] ?: translate(source).also {
        // The screen has far fewer labels; bound old values from changing subtitles anyway.
        if (terms.size == 256) terms.remove(terms.keys.first())
        terms[source] = it
    }
}

private val settingsSearchWhitespace = Regex("""[\p{javaWhitespace}\p{Zs}]+""")

/** Accept pasted queries, including ideographic and non-breaking whitespace from translated copy. */
internal fun settingsSearchWords(query: String): List<String> =
    settingsSearchWhitespace.splitToSequence(query).filter(String::isNotEmpty).toList()

internal fun matchesSettingsSearchWords(terms: List<String>, words: List<String>): Boolean =
    words.all { word -> terms.any { it.contains(word, ignoreCase = true) } }
