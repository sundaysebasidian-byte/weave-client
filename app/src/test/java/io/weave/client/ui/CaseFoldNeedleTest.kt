package io.weave.client.ui

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaseFoldNeedleTest {
    @Test fun concurrentFirstUseStillMatchesPlatformIncludingTheZeroSentinel() {
        val workers = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val checks = List(4) {
                workers.submit {
                    for (code in 0..0xffff) {
                        val ch = code.toChar()
                        val folded = ch.uppercaseChar().lowercaseChar().toString()
                        val text = ch.toString()
                        assertEquals(text.contains(folded, ignoreCase = true), CaseFoldNeedle(folded).foundIn(text))
                    }
                }
            }
            checks.forEach { it.get() }
        } finally {
            workers.shutdownNow()
        }
        for (needle in listOf("", "0", "000", "09", "٠٩", "０９", "\u0000")) {
            for (name in listOf("", "𝟘𝟡", "A0009", "09", "٠٩", "０９", "A\u0000B")) {
                assertEquals(name.contains(needle, true), CaseFoldNeedle(needle).foundIn(name))
            }
        }
    }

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
