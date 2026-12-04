package io.weave.client.subscription

import io.weave.client.domain.NodeDisplayName
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ManualSocksNodeTest {
    @Test fun supplementaryNamesAndCredentialsRoundTripButMalformedTextIsRejected() {
        val label = "𠮷野家 🌙"
        val password = "🌙".repeat(63) + "abc"
        val node = ManualSocksNode(label, "localhost", "1080", "𠮷", password).materialize()
        val restored = requireNotNull(ManualSocksNode.read(node))
        assertEquals(label, restored.name)
        assertEquals(password, restored.password)
        assertEquals("𠮷", restored.user)
        for (bad in listOf("\uD800", "\uDC00", "\uDB40\uDC01", "a\u0000b")) {
            assertThrows(IllegalArgumentException::class.java) {
                ManualSocksNode(bad, "localhost", "1080", "", "").materialize()
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManualSocksNode(label, "localhost", "1080", "𠮷", password + "d").materialize()
        }
    }
    @Test fun roundTripReplacesOnlyExplicitFields() {
        val first = ManualSocksNode("A", "localhost", "1080", "user", "fixture-pass")
        val old = first.materialize() + ("interface-name" to "loopback-fixture") + ("ip-version" to "ipv4")
        val edited = ManualSocksNode("A", "127.0.0.1", "12080", "", "").materialize(old)
        assertEquals("loopback-fixture", edited["interface-name"])
        assertEquals("ipv4", edited["ip-version"])
        assertEquals(12080, edited["port"])
        assertEquals(false, edited["udp"])
        assertFalse(edited.containsKey("password"))
        assertEquals("fixture-pass", ManualSocksNode.read(old)!!.password)
        assertFalse(first.toString().contains("fixture-pass"))
    }
    @Test fun routeIdentityAndScopeCannotBeChangedThroughTheEditor() {
        val old = ManualSocksNode("A", "localhost", "1080", "", "").materialize()
        assertThrows(IllegalArgumentException::class.java) { ManualSocksNode("B", "localhost", "1080", "", "").materialize(old) }
        assertNull(ManualSocksNode.read(old + ("type" to "http")))
        assertNull(ManualSocksNode.read(old + ("udp" to true)))
        assertNull(ManualSocksNode.read(old + ("tls" to true)))
        assertNull(ManualSocksNode.read(old + ("future-option" to mapOf("opaque" to 42))))
        assertThrows(IllegalArgumentException::class.java) {
            ManualSocksNode.singleEntry(mapOf("proxies" to listOf(old), "foreign" to 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManualSocksNode.singleEntry(mapOf("proxies" to listOf(old, "trailing")))
        }
        for (host in listOf("https://x", "host:333", ".", "-host", "h.ä", "fe80::1", "256.0.0.1", "127.1", "127.00.0.1", "2130706433")) {
            assertThrows(IllegalArgumentException::class.java) { ManualSocksNode("A", host, "1080", "", "").materialize() }
        }
        for (port in listOf("abc", "65536", "0", "-1", "003")) {
            assertThrows(IllegalArgumentException::class.java) { ManualSocksNode("A", "localhost", port, "", "").materialize() }
        }
        assertThrows(IllegalArgumentException::class.java) { ManualSocksNode("A","localhost","1080","", "secret").materialize() }
    }

    @Test fun displayedManualLabelSurvivesYamlNormalizationAndStoredIndexRoundTrip() = runBlocking {
        val preparation = SubscriptionPreparation(
            ClashProviderResolver(fetch = { error("Offline export should not fetch") }), SubscriptionPayloadParser(),
        )
        for (scalar in listOf("𠮷", "𡺄", "🌙", "🧶", "🧑🏽", "𐐷")) {
            for (tail in listOf("尾", ": #quoted", " · 末", " \\U0001F319")) {
                for (padding in listOf(0, 64 - 1 - scalar.length - tail.length)) {
                    val label = "名" + "甲".repeat(padding) + scalar + tail
                    val editor = ManualSocksNode(label, "localhost", "1080", "", "")
                    val input = ClashYamlCodec.write(mapOf("proxies" to listOf(editor.materialize())))
                    val prepared = preparation.prepareOffline(input)
                    val parsed = prepared.second.nodes.single()
                    val diagnostic = "scalar=$scalar tail=$tail UTF-16 units=${label.length}"
                    assertEquals(diagnostic, label, parsed.name)
                    val raw = ManualSocksNode.singleEntry(ClashYamlCodec.read(prepared.first))
                    assertEquals(diagnostic, label, ManualSocksNode.read(raw)?.name)
                    val indexed = StoredNode("fixture-node", parsed.name, parsed.protocol)
                    val decoded = requireNotNull(decodeStoredSubscriptionNode(encodeStoredSubscriptionNode(indexed)))
                    val record = StoredSubscription("fixture", label, 1, prepared.second.format, listOf(decoded),
                        hasPayload = true, manualNode = true)
                    val visible = projectStoredSubscriptionNodes(listOf(record)).single()
                    assertEquals(diagnostic, label, NodeDisplayName.core(visible.name))
                    assertEquals(indexed.id, visible.id)
                }
            }
        }
    }
}
