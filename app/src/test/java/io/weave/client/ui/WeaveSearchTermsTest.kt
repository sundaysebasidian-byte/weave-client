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

    @Test fun updateHomeAliasesMatchInBothScriptsWithoutSelectingTheInAppUpdater() {
        val inAppTerms = listOf("应用更新", "應用更新", "App updates", "update", "release", "APK")
        for (query in listOf("更新主页", "更新主頁", "官网", "官網", "official update website", "homepage")) {
            assertTrue(query, WeaveSearchTerms(query).matchesWords(updateHomeSearchAliases))
            assertFalse(query, WeaveSearchTerms(query).matchesWords(inAppTerms))
        }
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

    @Test fun numberStartAndDigitRecognitionUseWholeCodePoints() {
        val number = WeaveSearchTerms("Fixture 42")
        assertFalse(number.matchesOne("Fixture 𝟙42"))
        assertTrue(number.matchesOne("Fixture 🌙42"))
        assertTrue(number.matchesOne("Fixture 𝟙42 then 420"))
        val wide = WeaveSearchTerms("Fixture 𝟜𝟚")
        assertFalse(wide.matchesOne("Fixture 1𝟜𝟚"))
        assertTrue(wide.matchesOne("Fixture 𝟜𝟚0"))
        assertTrue(WeaveSearchTerms("42").matchesOne("Fixture 𝟙42"))
    }
}
