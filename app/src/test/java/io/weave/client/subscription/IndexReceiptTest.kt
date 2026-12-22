package io.weave.client.subscription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class IndexReceiptTest {
    private val envelope = "nonce-" + "a".repeat(5_000) + "-tag"

    @Test
    fun `the same envelope is recognised`() {
        assertEquals(IndexReceipt.of(envelope, 20), IndexReceipt.of(String(envelope.toCharArray()), 20))
    }

    @Test
    fun `a new encryption, length or node count is checked again`() {
        val receipt = IndexReceipt.of(envelope, 20)
        assertNotEquals(receipt, IndexReceipt.of(envelope, 21))
        assertNotEquals(receipt, IndexReceipt.of("other-" + envelope.drop(6), 20))
        assertNotEquals(receipt, IndexReceipt.of(envelope.dropLast(4) + "-gat", 20))
        assertNotEquals(receipt, IndexReceipt.of(envelope + "a", 20))
    }
}
