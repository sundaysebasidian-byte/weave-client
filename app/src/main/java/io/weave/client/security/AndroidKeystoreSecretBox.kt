package io.weave.client.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM envelope backed by a non-exportable Android Keystore key.
 *
 * Associated data binds ciphertext to its record ID, preventing encrypted subscription URLs from
 * being silently swapped between records.
 */
class AndroidKeystoreSecretBox : SecretBox {
    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): String {
        val cipher = initCipher(Cipher.ENCRYPT_MODE, null) { getOrCreateKey() }
        cipher.updateAAD(associatedData)
        val ciphertext = cipher.doFinal(plaintext)
        val iv = cipher.iv

        require(iv.size in 12..16) { "Unexpected AES-GCM IV length" }
        val envelope = ByteBuffer.allocate(2 + iv.size + ciphertext.size)
            .put(VERSION)
            .put(iv.size.toByte())
            .put(iv)
            .put(ciphertext)
            .array()
        return Base64.getEncoder().encodeToString(envelope)
    }

    override fun decrypt(envelope: String, associatedData: ByteArray): ByteArray {
        val bytes = runCatching { Base64.getDecoder().decode(envelope) }
            .getOrElse { throw SecretEnvelopeException("Encrypted value is not valid Base64", it) }
        if (bytes.size < MIN_ENVELOPE_BYTES) {
            throw SecretEnvelopeException("Encrypted value is truncated")
        }

        if (bytes[0] != VERSION) {
            throw SecretEnvelopeException("Unsupported encrypted value version")
        }
        val ivSize = bytes[1].toInt() and 0xff
        val ciphertextOffset = HEADER_BYTES + ivSize
        if (ivSize !in 12..16 || bytes.size - ciphertextOffset < GCM_TAG_BYTES) {
            throw SecretEnvelopeException("Encrypted value has invalid lengths")
        }

        return runCatching {
            // Never create a key while decrypting: a new key cannot open existing ciphertext,
            // and generating it from the VPN process could race the UI's first encryption.
            val spec = GCMParameterSpec(GCM_TAG_BITS, bytes, HEADER_BYTES, ivSize)
            initCipher(Cipher.DECRYPT_MODE, spec) { existingKey() }.run {
                updateAAD(associatedData)
                doFinal(bytes, ciphertextOffset, bytes.size - ciphertextOffset)
            }
        }.getOrElse {
            throw SecretEnvelopeException("Encrypted value authentication failed", it)
        }
    }

    private inline fun initCipher(
        mode: Int,
        spec: GCMParameterSpec?,
        keyProvider: () -> SecretKey,
    ): Cipher {
        val firstKey = keyProvider()
        return try {
            Cipher.getInstance(TRANSFORMATION).apply {
                if (spec == null) init(mode, firstKey) else init(mode, firstKey, spec)
            }
        } catch (error: Exception) {
            // If the cached opaque Keystore handle became stale, reload once before failing.
            if (cachedKey !== firstKey) throw error
            invalidateCachedKey(firstKey)
            val refreshed = keyProvider()
            Cipher.getInstance(TRANSFORMATION).apply {
                if (spec == null) init(mode, refreshed) else init(mode, refreshed, spec)
            }
        }
    }

    private fun existingKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(KEY_LOCK) {
            cachedKey?.let { return it }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            checkNotNull(keyStore.getKey(KEY_ALIAS, null) as? SecretKey) { "Keystore key is missing" }
                .also { cachedKey = it }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(KEY_LOCK) {
            cachedKey?.let { return it }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let {
                cachedKey = it
                return it
            }

            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
                init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .setRandomizedEncryptionRequired(true)
                        .build(),
                )
                generateKey()
            }.also { cachedKey = it }
        }
    }

    private fun invalidateCachedKey(expected: SecretKey) {
        synchronized(KEY_LOCK) {
            if (cachedKey === expected) cachedKey = null
        }
    }

    private companion object {
        // Prevent two first-use callers from replacing the same alias with different keys.
        val KEY_LOCK = Any()
        @Volatile
        var cachedKey: SecretKey? = null
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "weave.subscription.master.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
        const val HEADER_BYTES = 2
        const val MIN_ENVELOPE_BYTES = HEADER_BYTES + 12 + GCM_TAG_BYTES
        const val VERSION: Byte = 1
    }
}

class SecretEnvelopeException(
    message: String,
    cause: Throwable? = null,
) : SecurityException(message, cause)
