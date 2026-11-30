package io.weave.client.policy

import java.util.Base64
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyEd25519Test {
    private val encoder = Base64.getEncoder()
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // RFC 8032 section 7.1 test 1: an empty message, as an RFC 8410 public key.
    private val key = bytes("302a300506032b6570032100d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
    private val signature = bytes("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
        "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
    private fun verify(key: ByteArray = this.key, sig: ByteArray = signature, message: ByteArray = byteArrayOf()) =
        PolicyEd25519.verify(encoder.encodeToString(key), encoder.encodeToString(sig), message)

    @Test fun publicRfcVectorVerifiesWithoutRequestingAJcaProvider() {
        assertTrue(verify())
    }

    @Test fun changedMessageAndInvalidSignatureAreRejected() {
        assertFalse(verify(message = byteArrayOf(1)))
        assertFalse(verify(sig = signature.copyOf(63)))
        assertFalse(verify(sig = signature.copyOf().also { it[0] = 0 }))
    }

    @Test fun rejectsMalformedKeyTypeAndUnusablePublicPoint() {
        assertFalse(verify(key = key.copyOf(45)))
        assertFalse(verify(key = key.copyOf().also { it[8] = 0x6e })) // RFC 8410 X25519 OID
        assertFalse(verify(key = key.copyOf().also { it.fill(0, fromIndex = 12); it[12] = 1 }))
        assertFalse(PolicyEd25519.verify("not a key", "not a signature", byteArrayOf()))
    }
}
