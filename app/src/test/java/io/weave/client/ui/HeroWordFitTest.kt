package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class HeroWordFitTest {
    @Test fun `word boundaries and measured strings match the original label rules`() {
        val separators = listOf(' ', '\u00A0', '\n')
        val random = Random(364)
        val alphabet = "中あア가Äabc😀\u00A0 \n\t"
        val labels = listOf("", " 연결됨 ", "A\u00A0B\n中Android", "x\txyz", "🇯🇵 Tokyo", "已连接") +
            List(1500) { buildString { repeat(random.nextInt(50)) { append(alphabet[random.nextInt(alphabet.length)]) } } }
        for (label in labels) {
            val expected = label.split(*separators.toCharArray()).filter { word ->
                word.isNotEmpty() && word.none { c -> Character.UnicodeScript.of(c.code) in setOf(
                    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
                ) }
            }
            val seen = mutableListOf<String>()
            val width = widestUnbreakableWord(label) { seen += it; it.length * 3 }
            assertEquals(expected, seen)
            assertEquals((expected.maxOfOrNull { it.length } ?: 0) * 3, width)
        }
    }
}
