package io.weave.client.ui

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RegexLiteralGateTest {
    @Test fun findsOnlyCharactersEveryMatchMustContain() {
        assertEquals(" 个节点", requiredLiteral("^(\\d+) 个节点$"))
        assertEquals(" 项 · ", requiredLiteral("^完成 (\\d+)/(\\d+) 项 · (\\d+) ms$"))
        assertEquals(" [", requiredLiteral("^(.*) \\[(S0[1-6])\\]$"))
        assertEquals("版本 ", requiredLiteral("^版本 ([0-9]+[.][0-9]+[.][0-9]+(?:-rc[1-9][0-9]*)?)$"))
        assertEquals(" 已保存", requiredLiteral("^(订阅|节点)? 已保存$"))
        assertEquals("ab", requiredLiteral("^abc?d*$"))
        assertNull(requiredLiteral("^a|b$"))
        assertNull(requiredLiteral("(?i)^abc$"))
        assertNull(requiredLiteral("^(?=x)abc$"))
        assertNull(requiredLiteral("^(\\d+)$"))
        assertNull(requiredLiteral("^\\u0041bc$"))
        assertNull(requiredLiteral("^\\x41bc$"))
        assertNull(requiredLiteral("^\\cAbc$"))
    }

    @Test fun gatedMatchesAgreeWithPlainRegex() {
        val patterns = listOf(
            "^(\\d+) 个节点$",
            "^完成 (\\d+)/(\\d+) 项 · (\\d+) ms$",
            "^(.*) \\[(S0[1-6])\\]$",
            "^版本 ([0-9]+[.][0-9]+[.][0-9]+(?:-rc[1-9][0-9]*)?)$",
            "^(订阅|节点)? 已保存$",
            "^ab+c{2}d?e[xy]*f$",
            "^(ss|vmess) 节点 (\\d+)$",
        )
        val alphabet = "0123456789个节点完成项·ms /[]S0-6版本.rc订阅已保存abcdefxyvmess".toCharArray()
        val random = Random(41)
        for (pattern in patterns) {
            val gated = GatedRegex(pattern)
            val plain = Regex(pattern)
            repeat(20_000) {
                val text = String(CharArray(random.nextInt(0, 18)) { alphabet[random.nextInt(alphabet.size)] })
                assertEquals("$pattern / $text", plain.matchEntire(text)?.groupValues, gated.matchEntire(text)?.groupValues)
            }
        }
        assertEquals(listOf("12 个节点", "12"), GatedRegex("^(\\d+) 个节点$").matchEntire("12 个节点")?.groupValues)
        assertEquals(listOf("版本 0.4.20", "0.4.20"), GatedRegex("^版本 ([0-9]+[.][0-9]+[.][0-9]+(?:-rc[1-9][0-9]*)?)$").matchEntire("版本 0.4.20")?.groupValues)
    }
}
