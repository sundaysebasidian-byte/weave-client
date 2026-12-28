package io.weave.client.routing

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class RuleSetNameTest {
    @Test fun cutSupplementaryCharacterDoesNotCorruptSavedNameUtf8() {
        val prefix = "a".repeat(59)
        val pasted = prefix + "\uD83D\uDE80" + "tail"
        val editor = clipRuleSetName(pasted)
        val stored = clipRuleSetName((" " + pasted + " ").trim())
        assertEquals(prefix, editor)
        assertEquals(prefix, stored)
        assertEquals(stored, stored.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
    }
    @Test fun wholeSupplementaryCharacterAndExistingShortNamesRemainExact() {
        val full = "a".repeat(58) + "\uD83D\uDE80"
        assertEquals(full, clipRuleSetName(full))
        assertEquals(full, clipRuleSetName(full + "extra"))
        assertEquals("汉字🚀", clipRuleSetName("汉字🚀"))
        assertEquals("a".repeat(60), clipRuleSetName("a".repeat(61)))
    }
    @Test fun randomizedWellFormedNamesClipToCompleteCodePointAtSameLimit() {
        val random = Random(199)
        repeat(5000) {
            val raw = buildString {
                repeat(random.nextInt(0,120)) {
                    appendCodePoint(listOf(0x20,0x61,0x4E2D,0x1F680,0x20000,0x1F9F5)[random.nextInt(6)])
                }
            }
            var end=0
            while(end<raw.length){
                val width=Character.charCount(raw.codePointAt(end))
                if(end+width>60)break
                end+=width
            }
            val expected=raw.substring(0,end)
            val actual=clipRuleSetName(raw)
            assertEquals(expected,actual)
            assertEquals(actual,actual.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
        }
    }
}
