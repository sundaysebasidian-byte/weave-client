package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class HeroWordFitTest {
    private fun checkRuns(label: String, vararg expected: String) {
        val seen = mutableListOf<String>()
        val width = widestUnbreakableWord(label) { seen += it; it.codePointCount(0, it.length) * 3 }
        assertEquals(expected.toList(), seen)
        assertEquals((expected.maxOfOrNull { it.codePointCount(0, it.length) } ?: 0) * 3, width)
    }

    @Test fun ordinaryLocalizedLabelsKeepTheirSizing() {
        checkRuns("  Disconnected\nNot ready ", "Disconnected", "Not", "ready")
        checkRuns("已连接あア")
        checkRuns(" 연결됨 ", "연결됨")
        checkRuns("🇯🇵 Tokyo", "🇯🇵", "Tokyo")
    }
    @Test fun seededMixedScriptLabelsKeepTheirKnownNonbreakingRuns() {
        val random = kotlin.random.Random(364)
        val breaks = listOf(" ", "中", "あ", "ア", "𠀀", "\t", "\n")
        val words = listOf("VPN", "OpenSource", "20\u00A0ms", "연결됨", "🇯🇵", "Äb")
        repeat(1500) {
            val parts = List(random.nextInt(1, 12)) { words.random(random) }
            val label = buildString { for (part in parts) { append(breaks.random(random)); append(part) } }
            checkRuns(label, *parts.toTypedArray())
        }
    }
    @Test fun mixedScriptDoesNotHideAWordThatNeedsFitting() {
        checkRuns("连接Disconnected失败", "Disconnected")
        checkRuns("VPN有OpenSource连接", "VPN", "OpenSource")
        checkRuns("𠀀VPN𠀁", "VPN")
    }
    @Test fun explicitlyNonbreakingLabelsFitAsAUnit() {
        checkRuns("8\u00A0MiB 20\u202Fms", "8\u00A0MiB", "20\u202Fms")
        checkRuns("第\u00A01页", "第\u00A01")
        checkRuns("VPN第\u00A01页", "VPN", "第\u00A01")
        checkRuns("1\u00A0个VPN", "1\u00A0个", "VPN")
    }
    @Test fun explicitBreaksDoNotShrinkTheEntireHeadline() {
        checkRuns("one\ttwo\r\nthree\u200Bfour", "one", "two", "three", "four")
    }
}
