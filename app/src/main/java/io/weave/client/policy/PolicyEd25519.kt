package io.weave.client.policy

import java.util.Base64
import org.bouncycastle.math.ec.rfc8032.Ed25519

/** Policy v1 uses RFC 8410 Ed25519 SubjectPublicKeyInfo and an RFC 8032 signature. */
internal object PolicyEd25519 {
    // DER SEQUENCE { SEQUENCE { OID 1.3.101.112 }, BIT STRING (0 unused bits) }; no parameters.
    private val spkiPrefix = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

    fun verify(publicKeyBase64: String, signatureBase64: String, message: ByteArray): Boolean {
        val key: ByteArray
        val signature: ByteArray
        try {
            val decoder = Base64.getDecoder()
            key = decoder.decode(publicKeyBase64)
            signature = decoder.decode(signatureBase64)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (key.size != spkiPrefix.size + Ed25519.PUBLIC_KEY_SIZE ||
            signature.size != Ed25519.SIGNATURE_SIZE ||
            spkiPrefix.indices.any { key[it] != spkiPrefix[it] }
        ) return false

        // Use BC's lightweight implementation, not the OS's optional Ed25519 JCA services.
        val point = Ed25519.validatePublicKeyFullExport(key, spkiPrefix.size) ?: return false
        return Ed25519.verify(signature, 0, point, message, 0, message.size)
    }
}
