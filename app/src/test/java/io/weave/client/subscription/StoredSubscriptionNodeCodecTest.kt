package io.weave.client.subscription

import io.weave.client.lowerHex
import java.security.MessageDigest
import org.junit.Assert.assertEquals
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
