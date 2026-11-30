package io.weave.client.routing

import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Trust originates from an explicit local editor entry, never from a downloaded envelope. */
data class SignedRuleTrust(val publicKey: String, val version: Long = 0, val expiresAt: Long = 0) {
    override fun toString() = "SignedRuleTrust(version=$version)"
}

internal object SignedRuleFeed {
    private const val MAGIC = "WEAVE-SIGNED-RULES/1"
    private const val MAX_ENVELOPE = 2 * 1024 * 1024
    const val MAX_PIN = 128
    private val digits = Regex("[1-9][0-9]{0,18}")
    private val base64 = Regex("[a-zA-Z0-9+/]+={0,2}")
    private val p256 by lazy {
        AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
    }

    internal fun fingerprint(pin: String): String? {
        if (pin.length > MAX_PIN) return null
        return runCatching {
            val key = decodeKey(pin)
            MessageDigest.getInstance("SHA-256").digest(key.encoded)
                .joinToString(":") { "%02x".format(it) }
        }.getOrNull()
    }

    private fun decodeKey(pin: String): ECPublicKey {
        require(base64.matches(pin) && pin.length <= MAX_PIN)
        val bytes = Base64.getDecoder().decode(pin)
        require(Base64.getEncoder().encodeToString(bytes) == pin)
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)) as ECPublicKey
        require(key.encoded.contentEquals(bytes))
        require(key.params.curve == p256.curve && key.params.generator == p256.generator &&
            key.params.order == p256.order && key.params.cofactor == p256.cofactor)
        return key
    }

    internal data class Verified(val body: String, val version: Long, val expiresAt: Long)

    internal fun verify(
        envelope: String, trust: SignedRuleTrust, url: String, behavior: String, now: Long,
    ): Verified {
        try {
            require(envelope.length <= MAX_ENVELOPE)
            require(envelope.all { it in ' '..'~' || it == '\n' || it == '\t' || it == '\r' })
            val fields = envelope.split('\n', limit = 5)
            require(fields.size == 5 && fields[0] == MAGIC)
            val (_, rawVersion, rawExpiry, signature, body) = fields
            require(digits.matches(rawVersion) && digits.matches(rawExpiry))
            val version = rawVersion.toLong()
            val expiry = rawExpiry.toLong()
            require(version > trust.version && expiry > now && expiry <= 253402300799)
            require(signature.length in 1..104 && base64.matches(signature))
            val signatureBytes = Base64.getDecoder().decode(signature)
            require(Base64.getEncoder().encodeToString(signatureBytes) == signature)
            val signed = "$MAGIC\n$url\n$behavior\n$rawVersion\n$rawExpiry\n".toByteArray(Charsets.UTF_8)
            val key = decodeKey(trust.publicKey)
            require(Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(signed)
                update(body.toByteArray(Charsets.US_ASCII))
                verify(signatureBytes)
            })
            return Verified(body, version, expiry)
        } catch (_: Exception) {
            throw RuleSetException("规则集下载或签名校验失败，已保留旧版本")
        }
    }

    internal fun requireSamePublisher(stored: RemoteRuleSet, requested: RemoteRuleSet) {
        if (stored.signedTrust != null && (requested.signedTrust?.publicKey != stored.signedTrust.publicKey ||
                stored.url != requested.url || stored.behavior != requested.behavior)) {
            throw RuleSetException("不能更改已固定的规则集发布者")
        }
    }
}

/** Classical lists can reference geodata unavailable on this device; require manual updates. */
internal val RemoteRuleSet.supportsScheduledVerification: Boolean
    get() = enabled && signedTrust != null && behavior != RuleSetBehavior.CLASSICAL

/** The scheduler and a transaction's start/end gates share the same eligibility predicate. */
internal fun RemoteRuleSet.signedUpdateDue(now: Long): Boolean = autoRefresh && supportsScheduledVerification &&
    (updatedAtMillis ?: 0L) <= now - (24 * 60 * 60 * 1000L - 15 * 60 * 1000L)
