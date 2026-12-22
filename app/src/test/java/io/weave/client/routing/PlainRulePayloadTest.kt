package io.weave.client.routing

import io.weave.client.subscription.ClashYamlCodec
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The text scan may decline a list, but must never read one differently from the YAML library. */
class PlainRulePayloadTest {
    @Test
    fun `agrees with the YAML library on generated lists`() {
        val random = Random(7)
        var used = 0
        repeat(20_000) {
            val text = buildString {
                if (random.nextInt(5) == 0) append(listOf("# 列表\n", "\n", "# a\rb\n", "---\n").random(random))
                append(if (random.nextInt(20) == 0) "payload: \n" else "payload:\n")
                val indent = " ".repeat(random.nextInt(4))
                repeat(1 + random.nextInt(4)) {
                    if (random.nextInt(15) == 0) append("# note\n")
                    append(if (random.nextInt(40) == 0) "$indent " else indent).append("- ").append(item(random))
                    append(if (random.nextInt(10) == 0) "\r\n" else "\n")
                }
            }
            val quick = PlainRulePayload.read(text) ?: return@repeat
            used++
            assertEquals(text, ClashYamlCodec.read(text)["payload"], quick)
        }
        assertTrue("the short path is no longer used: $used", used > 3_000)
    }

    @Test
    fun `reads the usual published forms`() {
        assertEquals(
            listOf("+.google.com", "DOMAIN-SUFFIX,a.example", "1.0.0.0/8", "2001:db8::/32"),
            PlainRulePayload.read(
                "# NAME: 列表\npayload:\n  - '+.google.com'\n  - DOMAIN-SUFFIX,a.example\n  - 1.0.0.0/8\n  - \"2001:db8::/32\"",
            ),
        )
    }

    @Test
    fun `declines text whose YAML value is not its text`() {
        listOf("1.5", "12:30", "true", "a", "'it''s'", "\"\\x41.b\"", "a.b # note", "*a.b", "a.b: c", "[a.b]", "a.b:")
            .forEach { assertNull(it, PlainRulePayload.read("payload:\n- $it\n")) }
        listOf("payload:\n", "other:\n- a.b\n", "payload:\n- a.b\nother: 1\n", "a.b\n", "payload: [a.b]\n")
            .forEach { assertNull(it, PlainRulePayload.read(it)) }
    }

    @Test
    fun `provider text stays the same for plain and escaped entries`() {
        val set = RemoteRuleSet(id = "11111111-2222-3333-4444-555555555555", name = "x", url = "https://x/y",
            behavior = RuleSetBehavior.CLASSICAL, action = LocalRuleAction.REJECT)
        val quote = { value: String -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }
        val entries = listOf("DOMAIN,a.example", "PROCESS-NAME,C:\\a", "DOMAIN-KEYWORD,香港", "PROCESS-NAME,say \"hi\"")
        assertEquals(
            "rule-providers:\n  ${quote(RuleSetCompiler.providerName(set))}:\n    type: inline\n    behavior: classical\n" +
                "    payload:\n" + entries.joinToString("") { "      - ${quote(it)}\n" },
            RuleSetCompiler.providers(listOf(set to entries), quote),
        )
    }

    private fun item(random: Random): String = when (random.nextInt(8)) {
        0 -> "'+.site${random.nextInt(99)}.example'"
        1 -> "\"DOMAIN,a${random.nextInt(99)}.example\""
        2 -> "DOMAIN-SUFFIX,a${random.nextInt(99)}.example"
        3 -> "10.${random.nextInt(255)}.0.0/16"
        4 -> "2001:db8:${random.nextInt(99)}::/48"
        else -> buildString { repeat(1 + random.nextInt(5)) { append(PARTS.random(random)) } }
    }

    private companion object {
        val PARTS = listOf(
            "a", "Z", "1", "0", ".", ",", "/", ":", "-", "_", "'", "\"", " ", "#", " #", ": ", "true", "0x1", "1e5", "+", "*",
            "\\", "香", "~", "null", "2026-12-22", "!", "&", "[", "{", "%", "@", "\t", "=",
        )
    }
}
