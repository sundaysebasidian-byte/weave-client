package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchWordsTest {
    private fun matches(query: String, category: String, vararg fields: String) =
        SettingsSearchWords.matches(SettingsSearchWords.query(query), listOf(SettingsSearchWords.fold(category)), fields.map(SettingsSearchWords::fold))

    @Test fun matchesCategoryTitleKeywordAndRowTitleWithoutBorrowingSiblingWords() {
        assertTrue(matches("引导　ＤＮＳ", "连接进阶", "引导 DNS", "bootstrap", "DoH"))
        assertTrue(matches("ＤＮＳ   连接", "连接进阶", "引导 DNS", "bootstrap", "DoH"))
        assertTrue(matches("DoH 引导", "连接进阶", "引导 DNS", "bootstrap", "DoH"))
        assertFalse(matches("DoH 直连", "连接进阶", "引导 DNS", "bootstrap", "DoH"))
        assertFalse(matches("DNS", "连接进阶", "系统 HTTP 代理", "proxy"))
        assertTrue(matches("连接进阶", "连接进阶", "自动更新订阅"))
        assertFalse(matches(" 　", "连接进阶", "DNS"))
    }

    @Test fun normalizesCommonKeyboardVariantsButKeepsSignificantScriptMarks() {
        assertTrue(matches("wi‑fi", "Connection", "Wi-Fi"))
        assertTrue(matches("ＡＰＫ", "About", "APK"))
        assertTrue(matches("réseau", "Réseau", "DNS"))
        assertFalse(matches("की", "क", "कि"))
    }

    @Test fun inputCapDoesNotSplitSupplementaryCharacters() {
        val prefix = "a".repeat(59)
        val finalCharacter = "𠮷"
        assertEquals(prefix + finalCharacter, SettingsSearchWords.limitInput(prefix + finalCharacter + "b"))
        assertEquals(finalCharacter.repeat(60), SettingsSearchWords.limitInput(finalCharacter.repeat(61)))
        assertEquals("a".repeat(60), SettingsSearchWords.limitInput("a".repeat(100_000)))
    }
}
