package io.weave.client.ui

import org.junit.Assert.*
import org.junit.Test

class WeaveSearchTermsTest {
    @Test fun settingTermsCanMatchTheSameRowAndItsSectionButNeverAnotherRow() {
        val dns = listOf("DNS 与连接", "DNS and connection")
        val query = WeaveSearchTerms(" dns　 服务器 ")
        assertTrue(query.matchesWords(listOf("首选服务器", "resolver"), dns))
        assertFalse(query.matchesWords(listOf("自动更新", "auto update"), dns))
        assertTrue(WeaveSearchTerms("更新 应用").matchesWords(listOf("应用更新")))
    }

    @Test fun wideLettersAndMixedWhitespaceMatchWithoutRemovingTheLiteralForm() {
        val query = WeaveSearchTerms("ＤＮＳ\t　超时")
        assertTrue(query.matchesOne("超时 · DNS"))
        assertTrue(query.matchesOne("ＤＮＳ 超时"))
        assertFalse(query.matchesOne("DNS · 延迟"))
        assertTrue(WeaveSearchTerms("\u00a0　\n").empty)
    }

    @Test fun longPasteNeverBreaksACharacterAtTheLimit() {
        for (limit in listOf(60, 100, 120)) {
            val prefix = "a".repeat(limit - 1)
            assertEquals(prefix, boundedSearchInput(prefix + "🌙" + "x", limit))
            assertEquals(prefix + "🌙", boundedSearchInput(prefix + "🌙" + "x", limit + 1))
            assertEquals(prefix + "d", boundedSearchInput(prefix + "done", limit))
        }
    }
}
