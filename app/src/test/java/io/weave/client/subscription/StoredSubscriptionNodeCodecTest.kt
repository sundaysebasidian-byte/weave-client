package io.weave.client.subscription

import io.weave.client.lowerHex
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Test

class StoredSubscriptionNodeCodecTest {
    @Test fun savedEncodingAndIdKeepLegacyBytes() {
        val node = StoredNode("fixture", "🚇서울.test", "VLESS")
        assertEquals(node, decodeStoredSubscriptionNode(encodeStoredSubscriptionNode(node)))
        assertEquals(StoredNode("fixture", "Desk", "ss"), decodeStoredSubscriptionNode("fixture.RGVzaw.c3M"))
        assertNull(decodeStoredSubscriptionNode("fixture.not-base64?.c3M"))
        val digest = MessageDigest.getInstance("SHA-256")
        for (number in 0..4) {
            val fingerprint = "vless\u0000${node.name}"
            assertEquals(MessageDigest.getInstance("SHA-256").digest("$fingerprint\u0000$number".toByteArray()).lowerHex(8),
                subscriptionNodeId(digest, fingerprint, number))
        }
    }

    @Test fun materializedIndexesShareOnlyCanonicalProtocolsAndRoundTripUnfamiliarOnes() {
        val same = (1..3000).map { i -> decodeStoredSubscriptionNode(encodeStoredSubscriptionNode(StoredNode("id-$i", "東京", "vless")))!! }
        same.forEach { assertSame(same[0].protocol, it.protocol) }
        for (protocol in listOf("VLESS", "外部", "extended-abc", "http", "")) {
            val node = StoredNode("id", "节点", protocol)
            assertEquals(node, decodeStoredSubscriptionNode(encodeStoredSubscriptionNode(node)))
        }
        assertEquals("ss", decodeStoredSubscriptionNode("id.Tg.c3M=")?.protocol)
    }

    @Test fun unreadableStoredTextCannotPretendToBeALiteralReplacementCharacter() {
        // A valid stored label may contain U+FFFD. Truncated UTF-8 in either field is not that label.
        val literal = StoredNode("id", "東京�", "custom�")
        assertEquals(literal, decodeStoredSubscriptionNode(encodeStoredSubscriptionNode(literal)))
        val bytes = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(byteArrayOf(0xe2.toByte(), 0x82.toByte()))
        assertNull(decodeStoredSubscriptionNode("id.$bytes.c3M"))
        assertNull(decodeStoredSubscriptionNode("id.Tg.$bytes"))
    }

    @Test fun duplicateLegacyIdsSelectTheSameNodeAsStableNameSorting() {
        val nodes = listOf(StoredNode("same", "Zulu", "http"), StoredNode("same", "ALPHA", "ss"),
            StoredNode("same", "alpha", "socks5"), StoredNode("other", "Bravo", "vless"))
        assertEquals(nodes.sortedByFoldedName { it.name }.distinctBy { it.id }.associateBy { it.id },
            indexRuntimeSubscriptionNodes(nodes))
    }

    @Test fun queryKeepsEmptyFieldsAndLastDuplicateValueWithoutChangingOrder() {
        assertEquals(listOf("key" to "b", "empty" to "", "tail" to "true"),
            readSubscriptionQuery("key=a&ignored&=skip&empty=&KEY=b&tail=true&&", String::lowercase, { it })
                .entries.map { it.key to it.value })
    }
}
