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

/** Accept pasted queries, including ideographic and non-breaking whitespace from translated copy. */
internal fun settingsSearchWords(query: String): List<String> = buildList {
    var start = 0
    for (index in query.indices) {
        if (!query[index].isWhitespace()) continue
        if (index > start) add(query.substring(start, index))
        start = index + 1
    }
    if (start < query.length) add(query.substring(start))
}

internal fun matchesSettingsSearchWords(terms: List<String>, words: List<String>): Boolean =
    words.all { word -> terms.any { it.contains(word, ignoreCase = true) } }
