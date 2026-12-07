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
