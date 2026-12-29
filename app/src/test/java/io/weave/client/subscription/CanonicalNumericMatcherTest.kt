package io.weave.client.subscription
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class CanonicalNumericMatcherTest {
    private val words = listOf("1.2.3.4", "2026-12-31", "123abc", "1e5", "0o17", "08", "00000000-0000-4000-8000-000000000001",
        "+1", "12:30", "100_000", "192.0.2.1", "1.0", "0xFF", "9", "3e4", "1.2e3", "123abc", "1.2.3.4",
        "99猫", "1🌧", "9\uD800", "9\uDC00", "1\u2028", "true", "a.example", "1\n2")
    private fun doc(order:List<String>):Map<String,Any?> = linkedMapOf("proxies" to order.mapIndexed { i, word ->
        linkedMapOf("name" to "node-$i", "server" to word, "password" to word, "port" to 443, "udp" to true)
    })
    @Test fun consecutiveMixedValuesNeverCarryRegexState() {
        val supported=words.filterNot { it.any { c -> c.isSurrogate() } || '\u2028' in it || it=="08" }
        for (ordered in listOf(supported, supported.reversed(), supported.filterIndexed { i, _ -> i % 2 == 0 } + supported)) {
            val input=doc(ordered)
            val general=ClashYamlCodec.writeGeneral(input)
            assertEquals(general,ClashYamlCodec.write(input))
            CanonicalClashYaml.write(input)?.let { assertEquals(general,it) }
            assertEquals(ClashYamlCodec.readGeneral(general),ClashYamlCodec.read(general))
        }
        val quick=doc(List(20){if(it%2==0) "192.0.2.$it" else "123abc"})
        assertNotNull(CanonicalClashYaml.write(quick))
        val s=ClashYamlCodec.write(quick)
        assertEquals(quick,CanonicalClashYaml.read(s))
    }
    @Test fun readerFallsBackForTypedOrUnsupportedScalars() {
        for(word in words.filterNot { it.any { c -> c.isSurrogate() } || '\u2028' in it }) {
            val text="proxies:\n- name: row\n  server: 192.0.2.1\n  port: 443\n  password: $word\n"
            val expected=runCatching { ClashYamlCodec.readGeneral(text) }.fold({it},{it.javaClass.name})
            val actual=runCatching { ClashYamlCodec.read(text) }.fold({it},{it.javaClass.name})
            assertEquals(word,expected,actual)
        }
    }
    @Test fun independentOperationsDoNotShareMatcherState() {
        val pool=Executors.newFixedThreadPool(3)
        try {
            val tasks=List(12) { worker -> Callable {
                repeat(10) {
                    val input=doc(List(24) { "192.0.$worker.$it" } + listOf("1e5","123abc","2026-12-31"))
                    val expected=ClashYamlCodec.writeGeneral(input)
                    assertEquals(expected,ClashYamlCodec.write(input))
                    assertEquals(ClashYamlCodec.readGeneral(expected),ClashYamlCodec.read(expected))
                }
                true
            }}
            assertTrue(pool.invokeAll(tasks).all { it.get() })
        } finally { pool.shutdownNow() }
    }
}
