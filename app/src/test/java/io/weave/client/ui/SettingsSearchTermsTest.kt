package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTermsTest {
    @Test fun pastedMixedLanguageKeywordsMatchAcrossDifferentLabelsInAnyOrder() {
        val words = settingsSearchWords("  VPN　直连\u00a0绕过 ")
        assertEquals(listOf("VPN", "直连", "绕过"), words)
        assertTrue(matchesSettingsSearchWords(listOf("直连应用绕过", "vpn"), words.reversed()))
        assertFalse(matchesSettingsSearchWords(listOf("vpn", "直连应用"), words))
        assertEquals(emptyList<String>(), settingsSearchWords("　\t "))
    }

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
