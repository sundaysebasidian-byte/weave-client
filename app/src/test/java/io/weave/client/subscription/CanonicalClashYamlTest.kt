package io.weave.client.subscription

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The short path may decline a document, but must never disagree with the full YAML library. */
class CanonicalClashYamlTest {
    @Test
    fun `agrees with the full reader and writer on generated documents`() {
        val random = Random(20261222)
        var written = 0
        var read = 0
        repeat(6_000) {
            val document = document(random)
            val expected = ClashYamlCodec.writeGeneral(document)
            CanonicalClashYaml.write(document)?.let { written++; assertEquals(expected, it) }
            for (text in listOf(expected, indented(expected), mutated(expected, random))) {
                val quick = CanonicalClashYaml.read(text) ?: continue
                read++
                val full = ClashYamlCodec.readGeneral(text)
                assertEquals(text, full, quick)
                // Also compares key order and number types.
                assertEquals(text, full.toString(), quick.toString())
            }
        }
        assertTrue("the short path is no longer used: $written, $read", written > 500 && read > 1_000)
    }

    @Test
    fun `ordinary stored nodes take the short path`() {
        val node = linkedMapOf<String, Any?>(
            "name" to "🇭🇰 香港 01", "type" to "vless", "server" to "hk.example.com", "port" to 443, "udp" to true,
            "uuid" to "00000000-0000-4000-8000-000000000001", "tls" to true, "alpn" to listOf("h2", "http/1.1"),
            "ws-opts" to linkedMapOf("path" to "/ws?ed=2048", "headers" to linkedMapOf("Host" to "cdn.example.com")),
        )
        val text = checkNotNull(CanonicalClashYaml.write(mapOf("proxies" to listOf(node))))
        assertEquals(ClashYamlCodec.writeGeneral(mapOf("proxies" to listOf(node))), text)
        assertEquals(mapOf("proxies" to listOf(node)), CanonicalClashYaml.read(text))
    }

    @Test
    fun `leaves everything unusual to the full parser`() {
        listOf(
            "proxies:\n- &a {name: x}\n- *a\n",
            "proxies: |\n  text\n",
            "a: 1\na: 2\n",
            "proxies:\n- name: !!str 1\n",
            "<<: {a: 1}\n",
        ).forEach { assertNull(it, CanonicalClashYaml.read(it)) }
        val shared = linkedMapOf<String, Any?>("Host" to "a.example")
        assertNotNull(ClashYamlCodec.writeGeneral(mapOf("a" to shared, "b" to shared)).takeIf { "&" in it })
        assertNull(CanonicalClashYaml.write(mapOf("a" to shared, "b" to shared)))
    }

    private fun indented(text: String) =
        "proxies:\n" + text.lines().drop(1).filter(String::isNotEmpty).joinToString("") { "  $it\n" }

    private fun mutated(text: String, random: Random): String {
        val result = StringBuilder(text)
        repeat(1 + random.nextInt(3)) {
            if (result.length <= 10) return@repeat
            val at = 9 + random.nextInt(result.length - 9)
            if (random.nextBoolean()) result.insert(at, FRAGMENTS.random(random)) else result.deleteCharAt(at)
        }
        return result.toString()
    }

    private fun document(random: Random): Map<String, Any?> = mapOf("proxies" to List(1 + random.nextInt(3)) {
        linkedMapOf<String, Any?>("name" to text(random)).apply {
            repeat(random.nextInt(5)) { put(KEYS[1 + random.nextInt(7)], value(random, 1)) }
        }
    })

    private fun value(random: Random, depth: Int): Any? = when (random.nextInt(if (depth > 3) 7 else 10)) {
        0 -> null
        1 -> random.nextBoolean()
        2 -> random.nextInt()
        3 -> random.nextLong()
        in 4..6 -> text(random)
        7 -> List(random.nextInt(4)) { value(random, depth + 1) }
        else -> LinkedHashMap<String, Any?>().apply {
            repeat(random.nextInt(5)) {
                put(KEYS[random.nextInt(if (random.nextInt(30) == 0) KEYS.size else 8)], value(random, depth + 1))
            }
        }
    }

    private fun text(random: Random): String = if (random.nextInt(4) == 0) WORDS.random(random) else buildString {
        repeat(random.nextInt(12) + if (random.nextInt(20) == 0) 60 else 0) { append(FRAGMENTS.random(random)) }
    }

    private companion object {
        val KEYS = listOf(
            "name", "type", "server", "port", "ws-opts", "headers", "Host", "alpn", "true", "on", "a_b", "1x", "x y", "null",
        )
        val WORDS = listOf(
            "true", "False", "NULL", "no", "2026-12-31", "0o17", "08", "0987", "1e5", "12:30", "", "-", "--", "---", "...",
            "-1", "+1", ".5", "1_0", "nUll", "aes-256-gcm",
        )
        val FRAGMENTS = listOf(
            "{Host: 'a'}", "{Host: '", "'}", "a", "B", "1", "0", " ", ":", ": ", "#", " #", "-", "'", "\"", "[", "]", "{", "}",
            "🇭🇰", "香港", ".", "e5", "0x", "true", "null", "~", "@", "%", "|", ",", "=", "/", "?", "&", "*", "!", "_", "+",
            "\n", "\t", "\u00a0", "\u0085", "\uFEFF", "yes", "1:30", "\\", "<<", ">", "`",
        )
    }
}
