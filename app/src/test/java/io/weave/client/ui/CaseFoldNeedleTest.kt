package io.weave.client.ui

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaseFoldNeedleTest {
    @Test fun agreesWithPlatformIgnoreCaseOnSpecialLetters() {
        val alphabet = "aAbBkKiIİısSſσΣςµμÿŸéÉǅǆǄKΩωΩ香港节点日本-_ 01".toCharArray()
        val random = Random(17)
        repeat(100_000) {
            val haystack = String(CharArray(random.nextInt(0, 12)) { alphabet[random.nextInt(alphabet.size)] })
            val term = String(CharArray(random.nextInt(0, 4)) { alphabet[random.nextInt(alphabet.size)] })
            assertEquals("'$haystack' / '$term'", haystack.contains(term, ignoreCase = true), CaseFoldNeedle(term).foundIn(haystack))
        }
    }

    @Test fun agreesWithPlatformIgnoreCaseAcrossTheBasicPlane() {
        val random = Random(29)
        fun bmp(): Char {
            while (true) {
                val c = random.nextInt(0, 65_536).toChar()
                if (!c.isSurrogate()) return c
            }
        }
        repeat(100_000) {
            val haystack = String(CharArray(random.nextInt(0, 6)) { bmp() })
            val term = String(CharArray(random.nextInt(1, 3)) {
                if (haystack.isNotEmpty() && random.nextBoolean()) {
                    val c = haystack[random.nextInt(haystack.length)]
                    if (random.nextBoolean()) c.uppercaseChar() else c.lowercaseChar()
                } else bmp()
            })
            assertEquals(haystack.contains(term, ignoreCase = true), CaseFoldNeedle(term).foundIn(haystack))
        }
    }

    @Test fun handlesEmojiNamesAndSurrogateTerms() {
        val name = "🇭🇰 香港 IPLC 01 Premium"
        assertTrue(CaseFoldNeedle("iplc").foundIn(name))
        assertTrue(CaseFoldNeedle("香港").foundIn(name))
        assertTrue(CaseFoldNeedle("🇭🇰").foundIn(name))
        assertTrue(CaseFoldNeedle("").foundIn(""))
        assertFalse(CaseFoldNeedle("日本").foundIn(name))
        assertFalse(CaseFoldNeedle("premium!").foundIn(name))
        assertEquals("𐐀x".contains("𐐨", ignoreCase = true), CaseFoldNeedle("𐐨").foundIn("𐐀x"))
    }
}
