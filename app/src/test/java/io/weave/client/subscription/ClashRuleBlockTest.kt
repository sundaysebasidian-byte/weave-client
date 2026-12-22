package io.weave.client.subscription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ClashRuleBlockTest {
    private val nodes = "proxies:\n- {name: 香港, type: ss, server: a.example, port: 443}\n"

    private fun nodesOf(text: String) = ClashYamlCodec.nodes(ClashYamlCodec.read(text))

    @Test
    fun `thousands of ordinary rules are dropped and the sections around them stay`() {
        val rules = (0 until 5_000).joinToString("") { "  - DOMAIN-SUFFIX,site$it.example,🚀 节点选择\n" }
        for (text in listOf("$nodes" + "rules:\n$rules", "rules:\n$rules$nodes", "mode: rule\nrules:\n$rules$nodes")) {
            val short = ClashRuleBlock.skip(text)
            assertTrue(short.length < 400)
            assertEquals(nodesOf(text), nodesOf(short))
        }
    }

    @Test
    fun `a rule continued on the next line still parses`() {
        val text = "rules:\n- DOMAIN,a.example,DIRECT\n- DOMAIN,b.example,\n  DIRECT\n- MATCH,DIRECT\n$nodes"
        assertEquals(nodesOf(text), nodesOf(ClashRuleBlock.skip(text)))
    }

    @Test
    fun `nothing else is removed`() {
        listOf(
            nodes,
            "rules:\n- MATCH\n$nodes",
            "rules:\n- 'DOMAIN,a.example,DIRECT'\n- 'MATCH,DIRECT'\n$nodes",
            "rules:\n- &a DOMAIN,a.example,DIRECT\n$nodes",
            "sub-rules:\n  rules:\n  - DOMAIN,a.example,DIRECT\n  - MATCH,DIRECT\n$nodes",
            "rules: []\n$nodes",
        ).forEach { assertSame(it, ClashRuleBlock.skip(it)) }
    }

    @Test
    fun `a line the parser must judge ends the skipped run`() {
        val text = "rules:\n- DOMAIN,a.example,DIRECT\n- DOMAIN,b.example,DIRECT\n- DOMAIN: broken # x\n$nodes"
        assertEquals("rules:\n- DOMAIN,b.example,DIRECT\n- DOMAIN: broken # x\n$nodes", ClashRuleBlock.skip(text))
    }
}
