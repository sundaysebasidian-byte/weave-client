package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsSearchTermsTest {
    @Test fun unchangedLabelsDoNotTranslateAgainAfterSubtitleChanges() {
        val translated = mutableListOf<String>()
        val terms = SettingsSearchTerms {
            translated += it
            listOf(it, "translation of $it")
        }
        listOf("DNS", "Weave Share", "off").forEach(terms::forSource)
        listOf("DNS", "Weave Share", "on").forEach(terms::forSource)
        assertEquals(listOf("off", "translation of off"), terms.forSource("off"))
        assertEquals(listOf("DNS", "Weave Share", "off", "on"), translated)
    }

    @Test fun changingLabelsCannotGrowTheCacheWithoutBound() {
        var translations = 0
        val terms = SettingsSearchTerms { translations++; listOf(it) }
        repeat(257) { terms.forSource("row $it") }
        terms.forSource("row 256")
        assertEquals(257, translations)
        terms.forSource("row 0")
        assertEquals(258, translations)
    }
}
